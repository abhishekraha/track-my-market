package market.storage;

import com.zaxxer.hikari.HikariConfig;
import com.zaxxer.hikari.HikariDataSource;
import market.portfolio.HoldingLot;

import javax.sql.DataSource;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Statement;
import java.util.ArrayList;
import java.util.Collection;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Objects;
import java.util.regex.Pattern;

/**
 * PostgreSQL implementation of {@link MarketStorageBackend} backed by HikariCP.
 * Supports configurable schema isolation and transactional atomic state replacement.
 */
public final class PostgresStorageBackend implements MarketStorageBackend {

    private static final int DEFAULT_MAX_POOL_SIZE = 5;
    private static final long DEFAULT_CONNECTION_TIMEOUT_MS = 5000L;
    private static final String POOL_NAME = "tmm-postgres";
    private static final Pattern VALID_SCHEMA_PATTERN = Pattern.compile("^[a-zA-Z_][a-zA-Z0-9_]*$");

    private final DataSource dataSource;
    private final String schema;
    private final boolean ownsDataSource;
    private volatile boolean watchlistInitialized;

    private final String selectWatchlistSql;
    private final String insertWatchlistIfAbsentSql;
    private final String deleteWatchlistSymbolSql;
    private final String clearWatchlistSql;
    private final String insertWatchlistBatchSql;
    private final String selectLotsSql;
    private final String updateLotSql;
    private final String insertLotSql;
    private final String deleteLotSql;
    private final String clearLotsSql;
    private final String insertLotBatchSql;

    public PostgresStorageBackend(PostgresCredentials creds) {
        this(createHikariDataSource(creds), creds.schema(), true);
    }

    public PostgresStorageBackend(DataSource dataSource, String schema) {
        this(dataSource, schema, false);
    }

    private PostgresStorageBackend(DataSource dataSource, String schema, boolean ownsDataSource) {
        this.dataSource = Objects.requireNonNull(dataSource, "dataSource must not be null");
        this.schema = validateAndNormalizeSchema(schema);
        this.ownsDataSource = ownsDataSource;

        String watchlistTable = this.schema + ".watchlist_symbols";
        String lotsTable = this.schema + ".holding_lots";

        this.selectWatchlistSql =
            "SELECT symbol FROM " + watchlistTable + " ORDER BY display_order ASC, created_at_ms ASC, symbol ASC";
        this.insertWatchlistIfAbsentSql =
            "INSERT INTO " + watchlistTable + " (symbol, display_order, created_at_ms) "
                + "SELECT ?, COALESCE(MAX(display_order), -1) + 1, ? FROM " + watchlistTable + " "
                + "ON CONFLICT DO NOTHING";
        this.deleteWatchlistSymbolSql =
            "DELETE FROM " + watchlistTable + " WHERE symbol = ?";
        this.clearWatchlistSql =
            "DELETE FROM " + watchlistTable;
        this.insertWatchlistBatchSql =
            "INSERT INTO " + watchlistTable + " (symbol, display_order, created_at_ms) VALUES (?, ?, ?)";

        this.selectLotsSql =
            "SELECT id, symbol, quantity, buy_price, buy_date, notes, created_at_ms, updated_at_ms "
                + "FROM " + lotsTable + " ORDER BY created_at_ms ASC, id ASC";
        this.updateLotSql =
            "UPDATE " + lotsTable
                + " SET symbol = ?, quantity = ?, buy_price = ?, buy_date = ?, notes = ?, created_at_ms = ?, updated_at_ms = ? "
                + "WHERE id = ?";
        this.insertLotSql =
            "INSERT INTO " + lotsTable
                + " (id, symbol, quantity, buy_price, buy_date, notes, created_at_ms, updated_at_ms) "
                + "VALUES (?, ?, ?, ?, ?, ?, ?, ?)";
        this.deleteLotSql =
            "DELETE FROM " + lotsTable + " WHERE id = ?";
        this.clearLotsSql =
            "DELETE FROM " + lotsTable;
        this.insertLotBatchSql = this.insertLotSql;

        try {
            initSchema();
        } catch (RuntimeException e) {
            if (ownsDataSource && dataSource instanceof AutoCloseable closeable) {
                try {
                    closeable.close();
                } catch (Exception suppressed) {
                    e.addSuppressed(suppressed);
                }
            }
            throw e;
        }
    }

    private static HikariDataSource createHikariDataSource(PostgresCredentials creds) {
        Objects.requireNonNull(creds, "creds must not be null");
        creds.validate();

        HikariConfig config = new HikariConfig();
        config.setJdbcUrl(creds.jdbcUrl());
        config.setUsername(creds.username());
        config.setPassword(creds.password());
        config.setMaximumPoolSize(DEFAULT_MAX_POOL_SIZE);
        config.setConnectionTimeout(DEFAULT_CONNECTION_TIMEOUT_MS);
        config.setPoolName(POOL_NAME);
        return new HikariDataSource(config);
    }

    @Override
    public StorageMode mode() {
        return StorageMode.POSTGRES;
    }

    @Override
    public boolean isWatchlistInitialized() {
        return watchlistInitialized;
    }

    @Override
    public List<String> loadWatchlist() {
        List<String> symbols = new ArrayList<>();
        try (Connection conn = dataSource.getConnection();
             PreparedStatement ps = conn.prepareStatement(selectWatchlistSql);
             ResultSet rs = ps.executeQuery()) {
            while (rs.next()) {
                symbols.add(rs.getString(1));
            }
            return List.copyOf(symbols);
        } catch (SQLException e) {
            throw new IllegalStateException("Failed to load watchlist from PostgreSQL schema " + schema, e);
        }
    }

    @Override
    public void addWatchlistSymbol(String symbol) {
        String normalized = normalizeRequiredSymbol(symbol);
        long now = System.currentTimeMillis();
        try (Connection conn = dataSource.getConnection();
             PreparedStatement ps = conn.prepareStatement(insertWatchlistIfAbsentSql)) {
            ps.setString(1, normalized);
            ps.setLong(2, now);
            ps.executeUpdate();
        } catch (SQLException e) {
            throw new IllegalStateException("Failed to add watchlist symbol to PostgreSQL schema " + schema, e);
        }
    }

    @Override
    public void removeWatchlistSymbol(String symbol) {
        String normalized = normalizeRequiredSymbol(symbol);
        try (Connection conn = dataSource.getConnection();
             PreparedStatement ps = conn.prepareStatement(deleteWatchlistSymbolSql)) {
            ps.setString(1, normalized);
            ps.executeUpdate();
        } catch (SQLException e) {
            throw new IllegalStateException("Failed to remove watchlist symbol from PostgreSQL schema " + schema, e);
        }
    }

    @Override
    public void saveWatchlist(List<String> symbols) {
        LinkedHashSet<String> normalized = normalizeSymbolSet(symbols);
        long now = System.currentTimeMillis();
        inTransaction("save watchlist", conn -> {
            try (PreparedStatement clearPs = conn.prepareStatement(clearWatchlistSql)) {
                clearPs.executeUpdate();
            }
            insertWatchlistBatch(conn, normalized, now);
        });
    }

    @Override
    public List<HoldingLot> loadLots() {
        List<HoldingLot> lots = new ArrayList<>();
        try (Connection conn = dataSource.getConnection();
             PreparedStatement ps = conn.prepareStatement(selectLotsSql);
             ResultSet rs = ps.executeQuery()) {
            while (rs.next()) {
                lots.add(new HoldingLot(
                    rs.getString(1),
                    rs.getString(2),
                    rs.getDouble(3),
                    rs.getDouble(4),
                    rs.getString(5),
                    rs.getString(6),
                    rs.getLong(7),
                    rs.getLong(8)
                ));
            }
            return List.copyOf(lots);
        } catch (SQLException e) {
            throw new IllegalStateException("Failed to load holding lots from PostgreSQL schema " + schema, e);
        }
    }

    @Override
    public void upsertLot(HoldingLot lot) {
        validateLot(lot);
        try {
            inTransaction("upsert holding lot", conn -> {
                if (executeLotUpdate(conn, lot) == 0) {
                    try (PreparedStatement insertPs = conn.prepareStatement(insertLotSql)) {
                        bindLot(insertPs, lot);
                        insertPs.executeUpdate();
                    }
                }
            });
        } catch (IllegalStateException e) {
            if (isUniqueViolation(e.getCause())) {
                inTransaction("upsert holding lot on conflict", conn -> executeLotUpdate(conn, lot));
                return;
            }
            throw e;
        }
    }

    private int executeLotUpdate(Connection conn, HoldingLot lot) throws SQLException {
        try (PreparedStatement updatePs = conn.prepareStatement(updateLotSql)) {
            updatePs.setString(1, lot.symbol());
            updatePs.setDouble(2, lot.quantity());
            updatePs.setDouble(3, lot.buyPrice());
            updatePs.setString(4, lot.buyDate());
            updatePs.setString(5, lot.notes());
            updatePs.setLong(6, lot.createdAtEpochMs());
            updatePs.setLong(7, lot.updatedAtEpochMs());
            updatePs.setString(8, lot.id());
            return updatePs.executeUpdate();
        }
    }

    private static boolean isUniqueViolation(Throwable cause) {
        while (cause != null) {
            if (cause instanceof SQLException sqlEx && "23505".equals(sqlEx.getSQLState())) {
                return true;
            }
            cause = cause.getCause();
        }
        return false;
    }

    @Override
    public boolean deleteLot(String id) {
        if (id == null || id.isBlank()) {
            return false;
        }
        try (Connection conn = dataSource.getConnection();
             PreparedStatement ps = conn.prepareStatement(deleteLotSql)) {
            ps.setString(1, id);
            return ps.executeUpdate() > 0;
        } catch (SQLException e) {
            throw new IllegalStateException("Failed to delete holding lot from PostgreSQL schema " + schema, e);
        }
    }

    @Override
    public void replaceAll(List<String> watchlist, List<HoldingLot> lots) {
        LinkedHashSet<String> nextWatchlist = normalizeSymbolSet(watchlist);
        LinkedHashMap<String, HoldingLot> nextLots = new LinkedHashMap<>();
        if (lots != null) {
            for (HoldingLot lot : lots) {
                if (lot != null) {
                    validateLot(lot);
                    nextLots.put(lot.id(), lot);
                }
            }
        }
        long now = System.currentTimeMillis();
        inTransaction("replace all data", conn -> {
            try (PreparedStatement clearWatchlistPs = conn.prepareStatement(clearWatchlistSql);
                 PreparedStatement clearLotsPs = conn.prepareStatement(clearLotsSql)) {
                clearWatchlistPs.executeUpdate();
                clearLotsPs.executeUpdate();
            }
            insertWatchlistBatch(conn, nextWatchlist, now);
            insertLotsBatch(conn, nextLots.values());
        });
    }

    @Override
    public void testConnection() {
        try (Connection conn = dataSource.getConnection();
             PreparedStatement ps = conn.prepareStatement("SELECT 1");
             ResultSet rs = ps.executeQuery()) {
            if (!rs.next()) {
                throw new IllegalStateException("PostgreSQL connection test returned no rows");
            }
        } catch (SQLException e) {
            throw new IllegalStateException("PostgreSQL connection test failed", e);
        }
    }

    @Override
    public void close() {
        if (ownsDataSource && dataSource instanceof AutoCloseable closeable) {
            try {
                closeable.close();
            } catch (Exception e) {
                throw new IllegalStateException("Failed to close PostgreSQL DataSource", e);
            }
        }
    }

    private void initSchema() {
        try (Connection conn = dataSource.getConnection();
             Statement stmt = conn.createStatement()) {
            this.watchlistInitialized = tableExists(conn, schema, "watchlist_symbols");
            if (!PostgresCredentials.DEFAULT_SCHEMA.equalsIgnoreCase(schema)) {
                stmt.execute("CREATE SCHEMA IF NOT EXISTS " + schema);
            }
            stmt.execute(
                "CREATE TABLE IF NOT EXISTS " + schema + ".watchlist_symbols ("
                    + "symbol VARCHAR(32) PRIMARY KEY, "
                    + "display_order INT NOT NULL, "
                    + "created_at_ms BIGINT NOT NULL"
                    + ")"
            );
            stmt.execute(
                "CREATE TABLE IF NOT EXISTS " + schema + ".holding_lots ("
                    + "id VARCHAR(64) PRIMARY KEY, "
                    + "symbol VARCHAR(32) NOT NULL, "
                    + "quantity DOUBLE PRECISION NOT NULL, "
                    + "buy_price DOUBLE PRECISION NOT NULL, "
                    + "buy_date VARCHAR(16) NOT NULL, "
                    + "notes TEXT NOT NULL DEFAULT '', "
                    + "created_at_ms BIGINT NOT NULL, "
                    + "updated_at_ms BIGINT NOT NULL"
                    + ")"
            );
            stmt.execute(
                "CREATE INDEX IF NOT EXISTS idx_holding_lots_symbol ON " + schema + ".holding_lots (symbol)"
            );
        } catch (SQLException e) {
            throw new IllegalStateException("Failed to initialize PostgreSQL schema " + schema, e);
        }
    }

    private static boolean tableExists(Connection conn, String schema, String tableName) {
        try (ResultSet rs = conn.getMetaData().getTables(null, schema, tableName, new String[]{"TABLE"})) {
            if (rs.next()) {
                return true;
            }
        } catch (SQLException ignored) {
            return false;
        }
        try (ResultSet rs = conn.getMetaData().getTables(
            null,
            schema.toUpperCase(Locale.ROOT),
            tableName.toUpperCase(Locale.ROOT),
            new String[]{"TABLE"}
        )) {
            return rs.next();
        } catch (SQLException ignored) {
            return false;
        }
    }

    private void insertWatchlistBatch(Connection conn, Collection<String> symbols, long timestampMs) throws SQLException {
        if (symbols.isEmpty()) {
            return;
        }
        try (PreparedStatement ps = conn.prepareStatement(insertWatchlistBatchSql)) {
            int order = 0;
            for (String symbol : symbols) {
                ps.setString(1, symbol);
                ps.setInt(2, order++);
                ps.setLong(3, timestampMs);
                ps.addBatch();
            }
            ps.executeBatch();
        }
    }

    private void insertLotsBatch(Connection conn, Collection<HoldingLot> lots) throws SQLException {
        if (lots.isEmpty()) {
            return;
        }
        try (PreparedStatement ps = conn.prepareStatement(insertLotBatchSql)) {
            for (HoldingLot lot : lots) {
                bindLot(ps, lot);
                ps.addBatch();
            }
            ps.executeBatch();
        }
    }

    private void inTransaction(String operation, SqlWork work) {
        try (Connection conn = dataSource.getConnection()) {
            boolean previousAutoCommit = conn.getAutoCommit();
            conn.setAutoCommit(false);
            try {
                work.execute(conn);
                conn.commit();
            } catch (SQLException | RuntimeException e) {
                try {
                    conn.rollback();
                } catch (SQLException rollbackEx) {
                    e.addSuppressed(rollbackEx);
                }
                if (e instanceof RuntimeException runtimeEx) {
                    throw runtimeEx;
                }
                throw new IllegalStateException("Failed to " + operation + " in PostgreSQL schema " + schema, e);
            } finally {
                try {
                    conn.setAutoCommit(previousAutoCommit);
                } catch (SQLException ignored) {
                    // Best-effort restore before returning connection to pool
                }
            }
        } catch (SQLException e) {
            throw new IllegalStateException("Failed to " + operation + " in PostgreSQL schema " + schema, e);
        }
    }

    private static void bindLot(PreparedStatement ps, HoldingLot lot) throws SQLException {
        ps.setString(1, lot.id());
        ps.setString(2, lot.symbol());
        ps.setDouble(3, lot.quantity());
        ps.setDouble(4, lot.buyPrice());
        ps.setString(5, lot.buyDate());
        ps.setString(6, lot.notes());
        ps.setLong(7, lot.createdAtEpochMs());
        ps.setLong(8, lot.updatedAtEpochMs());
    }

    private static String validateAndNormalizeSchema(String schema) {
        if (schema == null || schema.isBlank()) {
            return PostgresCredentials.DEFAULT_SCHEMA;
        }
        String trimmed = schema.trim();
        if (!VALID_SCHEMA_PATTERN.matcher(trimmed).matches()) {
            throw new IllegalArgumentException(
                "Invalid PostgreSQL schema '" + trimmed + "': must match ^[a-zA-Z_][a-zA-Z0-9_]*$"
            );
        }
        return trimmed;
    }

    private static String normalizeRequiredSymbol(String symbol) {
        if (symbol == null || symbol.isBlank()) {
            throw new IllegalArgumentException("Symbol must not be null or blank");
        }
        return symbol.trim().toUpperCase(Locale.ROOT);
    }

    private static LinkedHashSet<String> normalizeSymbolSet(List<String> symbols) {
        LinkedHashSet<String> normalized = new LinkedHashSet<>();
        if (symbols != null) {
            for (String symbol : symbols) {
                if (symbol != null && !symbol.isBlank()) {
                    normalized.add(symbol.trim().toUpperCase(Locale.ROOT));
                }
            }
        }
        return normalized;
    }

    private static void validateLot(HoldingLot lot) {
        Objects.requireNonNull(lot, "lot must not be null");
        if (lot.id().isBlank()) {
            throw new IllegalArgumentException("lot id must not be blank");
        }
        if (lot.symbol().isBlank()) {
            throw new IllegalArgumentException("lot symbol must not be blank");
        }
        if (!Double.isFinite(lot.quantity()) || lot.quantity() <= 0) {
            throw new IllegalArgumentException("lot quantity must be finite and positive");
        }
        if (!Double.isFinite(lot.buyPrice()) || lot.buyPrice() <= 0) {
            throw new IllegalArgumentException("lot buyPrice must be finite and positive");
        }
    }

    @FunctionalInterface
    private interface SqlWork {
        void execute(Connection conn) throws SQLException;
    }
}
