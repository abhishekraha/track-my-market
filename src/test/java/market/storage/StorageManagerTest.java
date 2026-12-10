package market.storage;

import com.zaxxer.hikari.HikariConfig;
import com.zaxxer.hikari.HikariDataSource;
import market.portfolio.HoldingLot;
import market.portfolio.PortfolioRepository;
import market.provider.MarketDataProvider;
import market.storage.crypto.MachineKeyStore;
import market.web.WatchlistRepository;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.UUID;
import java.util.function.Consumer;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class StorageManagerTest {

    @TempDir
    Path tempDir;

    private MachineKeyStore newKeyStore() {
        return new MachineKeyStore(tempDir.resolve(".master.key"), "test-storage-manager-key");
    }

    private static HikariDataSource newH2PostgresDataSource() {
        String dbName = "tmm_mgr_" + UUID.randomUUID().toString().replace("-", "");
        HikariConfig config = new HikariConfig();
        config.setJdbcUrl("jdbc:h2:mem:" + dbName + ";MODE=PostgreSQL;DATABASE_TO_LOWER=TRUE;DEFAULT_NULL_ORDERING=HIGH;DB_CLOSE_DELAY=-1");
        config.setUsername("sa");
        config.setPassword("");
        config.setMaximumPoolSize(4);
        return new HikariDataSource(config);
    }

    private static PostgresCredentials sampleCreds() {
        return new PostgresCredentials("localhost", 5432, "track_my_market", "tmm", "secret-pass", "prefer", "public");
    }

    @Test
    @DisplayName("Boots into LOCAL_ENCRYPTED by default and persists mode in storage-mode.json")
    void bootsIntoLocalEncryptedByDefaultAndPersistsMode() throws Exception {
        Path localStore = tempDir.resolve("data/market-store.enc");
        Path legacyPortfolio = tempDir.resolve("data/portfolio.json");
        Path credsPath = tempDir.resolve("data/postgres-creds.enc");
        Path modePath = tempDir.resolve("data/storage-mode.json");

        try (StorageManager manager = new StorageManager(
            localStore, legacyPortfolio, credsPath, modePath, newKeyStore(),
            creds -> { throw new AssertionError("Postgres factory should not be called in LOCAL_ENCRYPTED mode"); }
        )) {
            assertThat(manager.activeBackend().mode()).isEqualTo(StorageMode.LOCAL_ENCRYPTED);
            assertThat(Files.exists(modePath)).isTrue();
            assertThat(Files.readString(modePath)).contains("LOCAL_ENCRYPTED");

            StorageManager.StorageStatus status = manager.status();
            assertThat(status.mode()).isEqualTo(StorageMode.LOCAL_ENCRYPTED);
            assertThat(status.watchlistCount()).isZero();
            assertThat(status.lotCount()).isZero();
            assertThat(status.postgresConfigured()).isFalse();
            assertThat(status.maskedPostgres()).isNull();
            assertThat(status.lastMigrationEpochMs()).isZero();
        }
    }

    @Test
    @DisplayName("Respects market.storage.mode system property when explicitly set")
    void respectsExplicitStorageModeSystemProperty() {
        Path localStore = tempDir.resolve("data/market-store.enc");
        Path legacyPortfolio = tempDir.resolve("data/portfolio.json");
        Path credsPath = tempDir.resolve("data/postgres-creds.enc");
        Path modePath = tempDir.resolve("data/storage-mode.json");
        MachineKeyStore keyStore = newKeyStore();

        EncryptedCredentialsStore credsStore = new EncryptedCredentialsStore(credsPath, keyStore);
        credsStore.save(sampleCreds());

        try (HikariDataSource ds = newH2PostgresDataSource()) {
            String previous = System.getProperty("market.storage.mode");
            System.setProperty("market.storage.mode", "POSTGRES");
            try (StorageManager manager = new StorageManager(
                localStore, legacyPortfolio, credsPath, modePath, keyStore,
                creds -> new PostgresStorageBackend(ds, "public")
            )) {
                assertThat(manager.activeBackend().mode()).isEqualTo(StorageMode.POSTGRES);
                assertThat(manager.status().mode()).isEqualTo(StorageMode.POSTGRES);
            } finally {
                if (previous == null) {
                    System.clearProperty("market.storage.mode");
                } else {
                    System.setProperty("market.storage.mode", previous);
                }
            }
        }
    }

    @Test
    @DisplayName("migrateLocalToPostgres MERGE unions watchlist, upserts local lots over existing Postgres lots, swaps repos, and keeps local backup")
    void migrateMergeUnionsWatchlistAndUpsertsLots() throws Exception {
        Path localStore = tempDir.resolve("data/market-store.enc");
        Path legacyPortfolio = tempDir.resolve("data/portfolio.json");
        Path credsPath = tempDir.resolve("data/postgres-creds.enc");
        Path modePath = tempDir.resolve("data/storage-mode.json");
        MachineKeyStore keyStore = newKeyStore();

        HoldingLot existingPgOnly = new HoldingLot("lot-pg-1", "MSFT", 2.0, 400.0, "2025-01-10", "pg only", 100L, 100L);
        HoldingLot existingPgConflict = new HoldingLot("lot-shared", "AAPL", 1.0, 150.0, "2025-02-01", "old pg", 200L, 200L);
        HoldingLot localOverride = new HoldingLot("lot-shared", "AAPL", 5.0, 185.0, "2025-02-01", "local wins", 200L, 300L);
        HoldingLot localOnly = new HoldingLot("lot-local-1", "TCS.NS", 10.0, 3800.0, "2025-03-15", "local only", 400L, 400L);

        try (HikariDataSource ds = newH2PostgresDataSource()) {
            // Seed existing Postgres data
            try (PostgresStorageBackend preSeed = new PostgresStorageBackend(ds, "public")) {
                preSeed.addWatchlistSymbol("MSFT");
                preSeed.addWatchlistSymbol("AAPL");
                preSeed.upsertLot(existingPgOnly);
                preSeed.upsertLot(existingPgConflict);
            }

            MarketDataProvider provider = new MarketDataProvider() {
                @Override public void start() {}
                @Override public void stop() {}
                @Override public void subscribe(List<String> symbols) {}
                @Override public void registerTickListener(Consumer<market.provider.RawMarketQuote> listener) {}
            };

            try (StorageManager manager = new StorageManager(
                localStore, legacyPortfolio, credsPath, modePath, keyStore,
                creds -> new PostgresStorageBackend(ds, "public")
            )) {
                WatchlistRepository watchlistRepo = new WatchlistRepository(manager.activeBackend(), provider, List.of());
                PortfolioRepository portfolioRepo = new PortfolioRepository(manager.activeBackend(), provider);
                manager.attachRepositories(watchlistRepo, portfolioRepo);

                watchlistRepo.addSymbol("AAPL");
                watchlistRepo.addSymbol("TCS.NS");
                portfolioRepo.addLot(localOverride);
                portfolioRepo.addLot(localOnly);

                StorageManager.MigrationResult result = manager.migrateLocalToPostgres(sampleCreds(), MigrationStrategy.MERGE);

                assertThat(result.mode()).isEqualTo(StorageMode.POSTGRES);
                assertThat(result.strategy()).isEqualTo(MigrationStrategy.MERGE);
                assertThat(result.watchlistCount()).isEqualTo(3);
                assertThat(result.lotCount()).isEqualTo(3);
                assertThat(result.migratedAtEpochMs()).isPositive();

                assertThat(manager.activeBackend().mode()).isEqualTo(StorageMode.POSTGRES);
                assertThat(manager.activeBackend().loadWatchlist()).containsExactly("MSFT", "AAPL", "TCS.NS");
                assertThat(watchlistRepo.getSymbols()).containsExactly("MSFT", "AAPL", "TCS.NS");

                List<HoldingLot> pgLots = manager.activeBackend().loadLots();
                assertThat(pgLots).hasSize(3);
                assertThat(pgLots).anySatisfy(lot -> {
                    assertThat(lot.id()).isEqualTo("lot-shared");
                    assertThat(lot.quantity()).isEqualTo(5.0);
                    assertThat(lot.notes()).isEqualTo("local wins");
                });

                List<HoldingLot> repoLots = portfolioRepo.getAllLots();
                assertThat(repoLots)
                    .extracting(HoldingLot::id)
                    .containsExactlyInAnyOrder("lot-pg-1", "lot-shared", "lot-local-1");
                assertThat(repoLots).anySatisfy(lot -> {
                    assertThat(lot.id()).isEqualTo("lot-shared");
                    assertThat(lot.quantity()).isEqualTo(5.0);
                    assertThat(lot.notes()).isEqualTo("local wins");
                });

                // Encrypted credentials saved and local encrypted backup preserved
                assertThat(manager.loadSavedCredentials()).isPresent();
                assertThat(Files.exists(localStore)).isTrue();
                assertThat(Files.readString(modePath)).contains("POSTGRES");

                // Subsequent writes through attached repos go to Postgres
                watchlistRepo.addSymbol("INFY.NS");
                assertThat(manager.activeBackend().loadWatchlist()).contains("INFY.NS");

                portfolioRepo.close();
            }
        }
    }

    @Test
    @DisplayName("migrateLocalToPostgres REPLACE replaces Postgres tables with local data")
    void migrateReplaceOverwritesPostgresTables() throws Exception {
        Path localStore = tempDir.resolve("data/market-store.enc");
        Path legacyPortfolio = tempDir.resolve("data/portfolio.json");
        Path credsPath = tempDir.resolve("data/postgres-creds.enc");
        Path modePath = tempDir.resolve("data/storage-mode.json");
        MachineKeyStore keyStore = newKeyStore();

        try (HikariDataSource ds = newH2PostgresDataSource()) {
            try (PostgresStorageBackend preSeed = new PostgresStorageBackend(ds, "public")) {
                preSeed.addWatchlistSymbol("OLD_PG");
                preSeed.upsertLot(new HoldingLot("old-pg-lot", "OLD_PG", 1.0, 10.0, "2024-01-01", "", 10L, 10L));
            }

            try (StorageManager manager = new StorageManager(
                localStore, legacyPortfolio, credsPath, modePath, keyStore,
                creds -> new PostgresStorageBackend(ds, "public")
            )) {
                manager.activeBackend().addWatchlistSymbol("TCS.NS");
                manager.activeBackend().upsertLot(new HoldingLot("local-1", "TCS.NS", 3.0, 3900.0, "2025-05-01", "keep", 50L, 50L));

                StorageManager.MigrationResult result = manager.migrateLocalToPostgres(sampleCreds(), MigrationStrategy.REPLACE);

                assertThat(result.strategy()).isEqualTo(MigrationStrategy.REPLACE);
                assertThat(result.watchlistCount()).isEqualTo(1);
                assertThat(result.lotCount()).isEqualTo(1);
                assertThat(manager.activeBackend().loadWatchlist()).containsExactly("TCS.NS");
                assertThat(manager.activeBackend().loadLots()).extracting(HoldingLot::id).containsExactly("local-1");
                assertThat(Files.exists(localStore)).isTrue();
            }
        }
    }

    @Test
    @DisplayName("Failed Postgres connection during migration leaves mode at LOCAL_ENCRYPTED and local data intact")
    void failedPostgresConnectionLeavesLocalModeAndDataIntact() throws Exception {
        Path localStore = tempDir.resolve("data/market-store.enc");
        Path legacyPortfolio = tempDir.resolve("data/portfolio.json");
        Path credsPath = tempDir.resolve("data/postgres-creds.enc");
        Path modePath = tempDir.resolve("data/storage-mode.json");
        MachineKeyStore keyStore = newKeyStore();

        try (StorageManager manager = new StorageManager(
            localStore, legacyPortfolio, credsPath, modePath, keyStore,
            creds -> { throw new IllegalStateException("Connection refused"); }
        )) {
            manager.activeBackend().addWatchlistSymbol("AAPL");
            manager.activeBackend().upsertLot(new HoldingLot("lot-1", "AAPL", 2.0, 180.0, "2025-01-05", "safe", 10L, 10L));

            assertThatThrownBy(() -> manager.migrateLocalToPostgres(sampleCreds(), MigrationStrategy.MERGE))
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("Connection refused");

            assertThat(manager.activeBackend().mode()).isEqualTo(StorageMode.LOCAL_ENCRYPTED);
            assertThat(manager.activeBackend().loadWatchlist()).containsExactly("AAPL");
            assertThat(manager.activeBackend().loadLots()).hasSize(1);
            assertThat(Files.readString(modePath)).contains("LOCAL_ENCRYPTED");
            assertThat(manager.loadSavedCredentials()).isEmpty();
        }
    }

    @Test
    @DisplayName("Rebooting StorageManager after migration loads encrypted credentials and connects to Postgres automatically")
    void rebootAfterMigrationConnectsToPostgresAutomatically() {
        Path localStore = tempDir.resolve("data/market-store.enc");
        Path legacyPortfolio = tempDir.resolve("data/portfolio.json");
        Path credsPath = tempDir.resolve("data/postgres-creds.enc");
        Path modePath = tempDir.resolve("data/storage-mode.json");
        MachineKeyStore keyStore = newKeyStore();

        try (HikariDataSource ds = newH2PostgresDataSource()) {
            try (StorageManager firstBoot = new StorageManager(
                localStore, legacyPortfolio, credsPath, modePath, keyStore,
                creds -> new PostgresStorageBackend(ds, "public")
            )) {
                firstBoot.activeBackend().addWatchlistSymbol("RELIANCE.NS");
                firstBoot.activeBackend().upsertLot(new HoldingLot("lot-r1", "RELIANCE.NS", 4.0, 2900.0, "2025-04-01", "", 100L, 100L));
                firstBoot.migrateLocalToPostgres(sampleCreds(), MigrationStrategy.REPLACE);
            }

            try (StorageManager secondBoot = new StorageManager(
                localStore, legacyPortfolio, credsPath, modePath, keyStore,
                creds -> new PostgresStorageBackend(ds, "public")
            )) {
                assertThat(secondBoot.activeBackend().mode()).isEqualTo(StorageMode.POSTGRES);
                assertThat(secondBoot.activeBackend().loadWatchlist()).containsExactly("RELIANCE.NS");
                assertThat(secondBoot.activeBackend().loadLots()).extracting(HoldingLot::id).containsExactly("lot-r1");
                assertThat(secondBoot.status().postgresConfigured()).isTrue();
                assertThat(secondBoot.status().lastMigrationEpochMs()).isPositive();
            }
        }
    }

    @Test
    @DisplayName("Failed first POSTGRES boot does not persist POSTGRES into storage-mode.json")
    void failedFirstPostgresBootDoesNotWriteModeFile() {
        Path localStore = tempDir.resolve("data/market-store.enc");
        Path legacyPortfolio = tempDir.resolve("data/portfolio.json");
        Path credsPath = tempDir.resolve("data/postgres-creds.enc");
        Path modePath = tempDir.resolve("data/storage-mode.json");
        MachineKeyStore keyStore = newKeyStore();

        EncryptedCredentialsStore credsStore = new EncryptedCredentialsStore(credsPath, keyStore);
        credsStore.save(sampleCreds());

        String previous = System.getProperty("market.storage.mode");
        System.setProperty("market.storage.mode", "POSTGRES");
        try {
            assertThatThrownBy(() -> new StorageManager(
                localStore, legacyPortfolio, credsPath, modePath, keyStore,
                creds -> { throw new IllegalStateException("PG unreachable"); }
            ))
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("PG unreachable");

            assertThat(Files.exists(modePath)).isFalse();
        } finally {
            if (previous == null) {
                System.clearProperty("market.storage.mode");
            } else {
                System.setProperty("market.storage.mode", previous);
            }
        }
    }
}
