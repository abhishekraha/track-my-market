package market.storage;

import com.zaxxer.hikari.HikariConfig;
import com.zaxxer.hikari.HikariDataSource;
import market.portfolio.HoldingLot;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import javax.sql.DataSource;
import java.lang.reflect.Proxy;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicInteger;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class PostgresStorageBackendTest {

    private static HikariDataSource newH2PostgresDataSource() {
        String dbName = "tmm_test_" + UUID.randomUUID().toString().replace("-", "");
        HikariConfig config = new HikariConfig();
        config.setJdbcUrl("jdbc:h2:mem:" + dbName + ";MODE=PostgreSQL;DATABASE_TO_LOWER=TRUE;DEFAULT_NULL_ORDERING=HIGH;DB_CLOSE_DELAY=-1");
        config.setUsername("sa");
        config.setPassword("");
        config.setMaximumPoolSize(4);
        return new HikariDataSource(config);
    }

    @Test
    @DisplayName("Auto-creates schema, tables, and symbol index on construction")
    void autoCreatesSchemaTablesAndIndex() throws Exception {
        try (HikariDataSource ds = newH2PostgresDataSource()) {
            PostgresStorageBackend backend = new PostgresStorageBackend(ds, "market_custom");
            assertThat(backend.mode()).isEqualTo(StorageMode.POSTGRES);

            try (Connection conn = ds.getConnection()) {
                assertThat(tableExists(conn, "market_custom", "watchlist_symbols")).isTrue();
                assertThat(tableExists(conn, "market_custom", "holding_lots")).isTrue();
                assertThat(indexExists(conn, "market_custom", "idx_holding_lots_symbol")).isTrue();
            }

            backend.close();
            assertThat(ds.isClosed()).isFalse();

            // Null or blank schema defaults to public
            try (PostgresStorageBackend defaultSchemaBackend = new PostgresStorageBackend(ds, "   ")) {
                defaultSchemaBackend.addWatchlistSymbol("AAPL");
                assertThat(defaultSchemaBackend.loadWatchlist()).containsExactly("AAPL");
            }
        }
    }

    @Test
    @DisplayName("Rejects invalid schema names, null inputs, and invalid PostgresCredentials at boundary")
    void rejectsInvalidSchemaAndCredentials() {
        try (HikariDataSource ds = newH2PostgresDataSource()) {
            assertThatThrownBy(() -> new PostgresStorageBackend(ds, "bad-schema;DROP"))
                .isInstanceOf(IllegalArgumentException.class);
            assertThatThrownBy(() -> new PostgresStorageBackend(null, "public"))
                .isInstanceOf(NullPointerException.class);
        }

        assertThatThrownBy(() -> new PostgresStorageBackend((PostgresCredentials) null))
            .isInstanceOf(NullPointerException.class);

        PostgresCredentials invalidCreds = new PostgresCredentials("", 5432, "db", "user", "pass", "prefer", "public");
        assertThatThrownBy(() -> new PostgresStorageBackend(invalidCreds))
            .isInstanceOf(IllegalArgumentException.class);
    }

    @Test
    @DisplayName("Watchlist add, duplicate add, saveWatchlist, and remove preserve order idempotently")
    void watchlistCrudAndOrdering() {
        try (HikariDataSource ds = newH2PostgresDataSource();
             PostgresStorageBackend backend = new PostgresStorageBackend(ds, "public")) {

            backend.addWatchlistSymbol("tcs.ns");
            backend.addWatchlistSymbol("AAPL");
            backend.addWatchlistSymbol("infy.ns");
            backend.addWatchlistSymbol("AAPL"); // duplicate is idempotent and keeps original order
            assertThat(backend.loadWatchlist()).containsExactly("TCS.NS", "AAPL", "INFY.NS");

            backend.removeWatchlistSymbol("aapl");
            assertThat(backend.loadWatchlist()).containsExactly("TCS.NS", "INFY.NS");

            backend.addWatchlistSymbol("MSFT");
            assertThat(backend.loadWatchlist()).containsExactly("TCS.NS", "INFY.NS", "MSFT");

            backend.saveWatchlist(List.of(" nvda ", "RELIANCE.NS", "NVDA", "   "));
            assertThat(backend.loadWatchlist()).containsExactly("NVDA", "RELIANCE.NS");

            assertThatThrownBy(() -> backend.addWatchlistSymbol("  "))
                .isInstanceOf(IllegalArgumentException.class);
            assertThatThrownBy(() -> backend.removeWatchlistSymbol(null))
                .isInstanceOf(IllegalArgumentException.class);
        }
    }

    @Test
    @DisplayName("Holding lot insert, upsert update, delete, and loadLots round-trip cleanly")
    void holdingLotCrudAndUpsert() {
        try (HikariDataSource ds = newH2PostgresDataSource();
             PostgresStorageBackend backend = new PostgresStorageBackend(ds, "public")) {

            HoldingLot lot1 = new HoldingLot(
                "lot-1",
                "AAPL",
                2.5,
                210.25,
                "2026-09-15",
                "Initial buy",
                100L,
                100L
            );
            HoldingLot lot2 = new HoldingLot(
                "lot-2",
                "TCS.NS",
                10.12345,
                4050.75,
                "2026-10-01",
                "India core\n\"long-term\"",
                200L,
                200L
            );
            HoldingLot updatedLot1 = new HoldingLot(
                "lot-1",
                "AAPL",
                4.0,
                215.5,
                "2026-09-15",
                "Averaged up",
                100L,
                350L
            );

            backend.upsertLot(lot1);
            backend.upsertLot(lot2);
            assertThat(backend.loadLots()).containsExactly(lot1, lot2);

            backend.upsertLot(updatedLot1);
            assertThat(backend.loadLots()).containsExactly(updatedLot1, lot2);

            assertThat(backend.deleteLot("lot-2")).isTrue();
            assertThat(backend.deleteLot("missing-lot")).isFalse();
            assertThat(backend.deleteLot("   ")).isFalse();
            assertThat(backend.loadLots()).containsExactly(updatedLot1);

            assertThatThrownBy(() -> backend.upsertLot(
                new HoldingLot("bad", "AAPL", 0.0, 100.0, "2026-10-01", "", 1L, 1L)
            )).isInstanceOf(IllegalArgumentException.class);
        }
    }

    @Test
    @DisplayName("replaceAll replaces watchlist and lots atomically on success")
    void replaceAllReplacesAtomically() {
        try (HikariDataSource ds = newH2PostgresDataSource();
             PostgresStorageBackend backend = new PostgresStorageBackend(ds, "public")) {

            HoldingLot oldLot = new HoldingLot("old-1", "IBM", 1.0, 150.0, "2026-01-01", "", 10L, 10L);
            backend.saveWatchlist(List.of("IBM", "ORCL"));
            backend.upsertLot(oldLot);

            HoldingLot newLotA = new HoldingLot("new-1", "NVDA", 4.0, 120.25, "2026-11-01", "AI", 20L, 20L);
            HoldingLot newLotB = new HoldingLot("new-2", "TCS.NS", 2.5, 4050.0, "2026-11-02", "India", 30L, 30L);

            backend.replaceAll(List.of(" nvda ", "TCS.NS", "NVDA"), List.of(newLotA, newLotB));

            assertThat(backend.loadWatchlist()).containsExactly("NVDA", "TCS.NS");
            assertThat(backend.loadLots()).containsExactly(newLotA, newLotB);
        }
    }

    @Test
    @DisplayName("replaceAll rolls back cleanly on SQL error preserving prior watchlist and lots")
    void replaceAllRollsBackOnFailure() {
        try (HikariDataSource ds = newH2PostgresDataSource()) {
            HoldingLot existingLot = new HoldingLot("keep-1", "AAPL", 3.0, 200.0, "2026-05-01", "Keep me", 50L, 50L);

            AtomicInteger failOnInsertLot = new AtomicInteger(0);
            DataSource flakyDs = wrapFailingOnBatchInsert(ds, failOnInsertLot);

            PostgresStorageBackend backend = new PostgresStorageBackend(flakyDs, "public");
            backend.saveWatchlist(List.of("AAPL", "MSFT"));
            backend.upsertLot(existingLot);

            failOnInsertLot.set(1);
            HoldingLot replacement = new HoldingLot("new-1", "NVDA", 2.0, 130.0, "2026-11-01", "", 60L, 60L);
            assertThatThrownBy(() -> backend.replaceAll(List.of("NVDA"), List.of(replacement)))
                .isInstanceOf(RuntimeException.class);

            failOnInsertLot.set(0);
            assertThat(backend.loadWatchlist()).containsExactly("AAPL", "MSFT");
            assertThat(backend.loadLots()).containsExactly(existingLot);
        }
    }

    @Test
    @DisplayName("testConnection executes SELECT 1 cleanly and fails when DataSource is closed")
    void testConnectionSelectOne() {
        HikariDataSource ds = newH2PostgresDataSource();
        PostgresStorageBackend backend = new PostgresStorageBackend(ds, "public");

        backend.testConnection();

        ds.close();
        assertThatThrownBy(backend::testConnection)
            .isInstanceOf(RuntimeException.class);
    }

    private static boolean tableExists(Connection conn, String schema, String table) throws SQLException {
        try (PreparedStatement ps = conn.prepareStatement(
            "SELECT 1 FROM information_schema.tables WHERE lower(table_schema) = lower(?) AND lower(table_name) = lower(?)"
        )) {
            ps.setString(1, schema);
            ps.setString(2, table);
            try (ResultSet rs = ps.executeQuery()) {
                return rs.next();
            }
        }
    }

    private static boolean indexExists(Connection conn, String schema, String indexName) throws SQLException {
        try (PreparedStatement ps = conn.prepareStatement(
            "SELECT 1 FROM information_schema.indexes WHERE lower(table_schema) = lower(?) AND lower(index_name) = lower(?)"
        )) {
            ps.setString(1, schema);
            ps.setString(2, indexName);
            try (ResultSet rs = ps.executeQuery()) {
                return rs.next();
            }
        }
    }

    private static DataSource wrapFailingOnBatchInsert(DataSource delegate, AtomicInteger failToggle) {
        return (DataSource) Proxy.newProxyInstance(
            DataSource.class.getClassLoader(),
            new Class<?>[]{DataSource.class},
            (proxy, method, args) -> {
                Object result = method.invoke(delegate, args);
                if ("getConnection".equals(method.getName()) && result instanceof Connection conn) {
                    return wrapConnection(conn, failToggle);
                }
                return result;
            }
        );
    }

    private static Connection wrapConnection(Connection delegate, AtomicInteger failToggle) {
        return (Connection) Proxy.newProxyInstance(
            Connection.class.getClassLoader(),
            new Class<?>[]{Connection.class},
            (proxy, method, args) -> {
                Object result = method.invoke(delegate, args);
                if ("prepareStatement".equals(method.getName())
                    && args != null && args.length > 0 && args[0] instanceof String sql
                    && sql.toLowerCase().contains("insert into") && sql.toLowerCase().contains("holding_lots")
                    && failToggle.get() == 1
                    && result instanceof PreparedStatement ps) {
                    return wrapFailingPreparedStatement(ps);
                }
                return result;
            }
        );
    }

    private static PreparedStatement wrapFailingPreparedStatement(PreparedStatement delegate) {
        return (PreparedStatement) Proxy.newProxyInstance(
            PreparedStatement.class.getClassLoader(),
            new Class<?>[]{PreparedStatement.class},
            (proxy, method, args) -> {
                if ("executeBatch".equals(method.getName()) || "executeUpdate".equals(method.getName())) {
                    throw new SQLException("Simulated batch insert failure");
                }
                return method.invoke(delegate, args);
            }
        );
    }
}
