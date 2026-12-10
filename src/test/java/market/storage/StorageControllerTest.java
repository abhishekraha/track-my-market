package market.storage;

import com.zaxxer.hikari.HikariConfig;
import com.zaxxer.hikari.HikariDataSource;
import market.alert.AlertJsonCodec;
import market.storage.crypto.MachineKeyStore;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Path;
import java.util.Map;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class StorageControllerTest {

    @TempDir
    Path tempDir;

    private MachineKeyStore newKeyStore() {
        return new MachineKeyStore(tempDir.resolve(".master.key"), "test-controller-key");
    }

    private static HikariDataSource newH2PostgresDataSource() {
        String dbName = "tmm_ctrl_" + UUID.randomUUID().toString().replace("-", "");
        HikariConfig config = new HikariConfig();
        config.setJdbcUrl("jdbc:h2:mem:" + dbName + ";MODE=PostgreSQL;DATABASE_TO_LOWER=TRUE;DEFAULT_NULL_ORDERING=HIGH;DB_CLOSE_DELAY=-1");
        config.setUsername("sa");
        config.setPassword("");
        config.setMaximumPoolSize(4);
        return new HikariDataSource(config);
    }

    private StorageManager newManager(HikariDataSource ds) {
        return new StorageManager(
            tempDir.resolve("data/market-store.enc"),
            tempDir.resolve("data/portfolio.json"),
            tempDir.resolve("data/postgres-creds.enc"),
            tempDir.resolve("data/storage-mode.json"),
            newKeyStore(),
            creds -> new PostgresStorageBackend(ds, "public")
        );
    }

    @Test
    @DisplayName("handleGetStatusJson masks saved PostgreSQL password and never exposes plaintext secret")
    void getStatusMasksPassword() {
        try (HikariDataSource ds = newH2PostgresDataSource();
             StorageManager manager = newManager(ds)) {
            StorageController controller = new StorageController(manager);

            String initialJson = controller.handleGetStatusJson();
            Map<String, Object> initial = AlertJsonCodec.parseJsonObject(initialJson);
            assertThat(initial).containsEntry("success", true);
            assertThat(initial).containsEntry("mode", "LOCAL_ENCRYPTED");
            assertThat(initial).containsEntry("postgresConfigured", false);

            manager.savePostgresCredentials(
                new PostgresCredentials("db.host", 5432, "market", "trader", "TopSecret#2026", "require", "public")
            );

            String configuredJson = controller.handleGetStatusJson();
            assertThat(configuredJson).doesNotContain("TopSecret#2026");
            assertThat(configuredJson).contains(PostgresCredentials.MASKED_PASSWORD);

            Map<String, Object> configured = AlertJsonCodec.parseJsonObject(configuredJson);
            assertThat(configured).containsEntry("postgresConfigured", true);
            @SuppressWarnings("unchecked")
            Map<String, Object> pg = (Map<String, Object>) configured.get("postgres");
            assertThat(pg).containsEntry("host", "db.host");
            assertThat(pg).containsEntry("password", PostgresCredentials.MASKED_PASSWORD);
        }
    }

    @Test
    @DisplayName("Resolves saved encrypted password when password is masked or omitted in test, config, and migrate")
    void resolvesSavedPasswordWhenMaskedOrOmitted() {
        try (HikariDataSource ds = newH2PostgresDataSource();
             StorageManager manager = newManager(ds)) {
            StorageController controller = new StorageController(manager);

            String saveInitial = controller.handleSavePostgresConfigJson("""
                {"host":"localhost","port":5432,"database":"tmm","username":"tmm","password":"RealPassword!","sslMode":"prefer","schema":"public"}
                """);
            assertThat(saveInitial).doesNotContain("RealPassword!");
            assertThat(saveInitial).contains("\"postgresConfigured\":true");

            // Masked password in test
            String testMasked = controller.handleTestPostgresJson("""
                {"host":"localhost","port":5432,"database":"tmm","username":"tmm","password":"********"}
                """);
            assertThat(AlertJsonCodec.parseJsonObject(testMasked)).containsEntry("success", true);

            // Omitted password in save config
            String saveOmitted = controller.handleSavePostgresConfigJson("""
                {"host":"localhost","port":5432,"database":"tmm","username":"tmm","sslMode":"require"}
                """);
            assertThat(AlertJsonCodec.parseJsonObject(saveOmitted)).containsEntry("success", true);
            assertThat(manager.loadSavedCredentials()).isPresent();
            assertThat(manager.loadSavedCredentials().get().password()).isEqualTo("RealPassword!");
            assertThat(manager.loadSavedCredentials().get().sslMode()).isEqualTo("require");

            // Omitted connection fields or masked password in migrate
            manager.activeBackend().addWatchlistSymbol("AAPL");
            String migrateRes = controller.handleMigrateJson("""
                {"host":"localhost","port":5432,"database":"tmm","username":"tmm","password":"********","strategy":"MERGE"}
                """);
            Map<String, Object> migrated = AlertJsonCodec.parseJsonObject(migrateRes);
            assertThat(migrated).containsEntry("success", true);
            assertThat(migrated).containsEntry("mode", "POSTGRES");
            assertThat(migrated).containsEntry("strategy", "MERGE");
            assertThat(((Number) migrated.get("watchlistCount")).intValue()).isEqualTo(1);
        }
    }

    @Test
    @DisplayName("Rejects invalid port, missing fields, bad migration strategy, and malformed JSON")
    void validatesBoundaryInputs() {
        try (HikariDataSource ds = newH2PostgresDataSource();
             StorageManager manager = newManager(ds)) {
            StorageController controller = new StorageController(manager);

            assertThatThrownBy(() -> controller.handleTestPostgresJson("{not-valid-json"))
                .isInstanceOf(IllegalArgumentException.class);

            assertThatThrownBy(() -> controller.handleTestPostgresJson("""
                {"host":"localhost","port":70000,"database":"tmm","username":"tmm","password":"pw"}
                """))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("port");

            assertThatThrownBy(() -> controller.handleSavePostgresConfigJson("""
                {"host":"","port":5432,"database":"tmm","username":"tmm","password":"pw"}
                """))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("host");

            assertThatThrownBy(() -> controller.handleMigrateJson("""
                {"host":"localhost","port":5432,"database":"tmm","username":"tmm","password":"pw","strategy":"INVALID_MODE"}
                """))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("strategy");

            assertThatThrownBy(() -> controller.handleTestPostgresJson("""
                {"host":"localhost","port":5432,"database":"tmm","username":"tmm","password":"********"}
                """))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("password");
        }
    }
}
