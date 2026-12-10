package market.storage;

import market.storage.crypto.MachineKeyStore;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Arrays;
import java.util.Map;
import java.util.Optional;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class EncryptedCredentialsStoreTest {

    @TempDir
    Path tempDir;

    private MachineKeyStore newKeyStore() {
        return new MachineKeyStore(tempDir.resolve(".master.key"), "test-storage-passphrase");
    }

    @Test
    @DisplayName("Saving credentials writes TMM1 encrypted binary without plaintext host, username, or password")
    void saveWritesEncryptedBinaryWithoutPlaintextSecrets() throws Exception {
        Path credsPath = tempDir.resolve("data").resolve("postgres-creds.enc");
        EncryptedCredentialsStore store = new EncryptedCredentialsStore(credsPath, newKeyStore());

        PostgresCredentials creds = new PostgresCredentials(
            "db.internal.example",
            5432,
            "track_my_market",
            "tmm_admin",
            "SuperSecret!Pass#99",
            "require",
            "trading"
        );

        store.save(creds);

        assertThat(Files.exists(credsPath)).isTrue();
        byte[] raw = Files.readAllBytes(credsPath);
        assertThat(raw.length).isGreaterThan(32);
        assertThat(Arrays.copyOfRange(raw, 0, 4))
            .isEqualTo("TMM1".getBytes(StandardCharsets.US_ASCII));
        assertThat(containsAscii(raw, "SuperSecret!Pass#99")).isFalse();
        assertThat(containsAscii(raw, "db.internal.example")).isFalse();
        assertThat(containsAscii(raw, "tmm_admin")).isFalse();
        assertThat(containsAscii(raw, "track_my_market")).isFalse();
    }

    @Test
    @DisplayName("Loading decrypts and restores all credential fields accurately")
    void loadDecryptsAndRestoresAllFields() {
        Path credsPath = tempDir.resolve("postgres-creds.enc");
        MachineKeyStore keyStore = newKeyStore();
        EncryptedCredentialsStore store = new EncryptedCredentialsStore(credsPath, keyStore);

        PostgresCredentials original = new PostgresCredentials(
            "pg.prod.local",
            6432,
            "market_db",
            "market_user",
            "p@ss\"with\\special\nchars",
            "verify-full",
            "portfolio_v2"
        );

        store.save(original);

        EncryptedCredentialsStore reloaded = new EncryptedCredentialsStore(credsPath, keyStore);
        Optional<PostgresCredentials> loaded = reloaded.load();

        assertThat(loaded).contains(original);
        assertThat(loaded.orElseThrow().jdbcUrl())
            .isEqualTo("jdbc:postgresql://pg.prod.local:6432/market_db?sslmode=verify-full");
    }

    @Test
    @DisplayName("masked() replaces password with ******** and validate() rejects invalid fields")
    void maskedAndValidateEnforceBoundaryRules() {
        PostgresCredentials valid = new PostgresCredentials(
            "localhost",
            5432,
            "market",
            "postgres",
            "plain-secret",
            "",
            ""
        );

        assertThat(valid.sslMode()).isEqualTo("prefer");
        assertThat(valid.schema()).isEqualTo("public");
        assertThat(valid.jdbcUrl()).isEqualTo("jdbc:postgresql://localhost:5432/market?sslmode=prefer");
        valid.validate();

        PostgresCredentials masked = valid.masked();
        assertThat(masked.password()).isEqualTo("********");
        assertThat(masked.host()).isEqualTo("localhost");
        assertThat(masked.port()).isEqualTo(5432);
        assertThat(masked.database()).isEqualTo("market");
        assertThat(masked.username()).isEqualTo("postgres");
        assertThat(masked.sslMode()).isEqualTo("prefer");
        assertThat(masked.schema()).isEqualTo("public");
        assertThat(valid.toString()).doesNotContain("plain-secret");

        for (String mode : new String[]{"disable", "allow", "prefer", "require", "verify-ca", "verify-full"}) {
            new PostgresCredentials("localhost", 5432, "market", "user", "pw", mode, "public").validate();
        }

        assertThatThrownBy(() -> new PostgresCredentials("  ", 5432, "market", "user", "pw", "prefer", "public").validate())
            .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> new PostgresCredentials("localhost", 5432, "", "user", "pw", "prefer", "public").validate())
            .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> new PostgresCredentials("localhost", 5432, "market", " ", "pw", "prefer", "public").validate())
            .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> new PostgresCredentials("localhost", 0, "market", "user", "pw", "prefer", "public").validate())
            .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> new PostgresCredentials("localhost", 65536, "market", "user", "pw", "prefer", "public").validate())
            .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> new PostgresCredentials("localhost", 5432, "market", "user", "pw", "bogus", "public").validate())
            .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> new PostgresCredentials("localhost", 5432, "market", "user", "pw", "prefer", "1bad").validate())
            .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> new PostgresCredentials("localhost", 5432, "market", "user", "pw", "prefer", "bad-schema;").validate())
            .isInstanceOf(IllegalArgumentException.class);
    }

    @Test
    @DisplayName("save() rejects invalid credentials without creating file")
    void saveRejectsInvalidCredentials() {
        Path credsPath = tempDir.resolve("postgres-creds.enc");
        EncryptedCredentialsStore store = new EncryptedCredentialsStore(credsPath, newKeyStore());
        PostgresCredentials invalid = new PostgresCredentials(" ", 5432, "market", "user", "pw", "prefer", "public");

        assertThatThrownBy(() -> store.save(invalid))
            .isInstanceOf(IllegalArgumentException.class);
        assertThat(Files.exists(credsPath)).isFalse();
    }

    @Test
    @DisplayName("clear() removes the stored encrypted file cleanly and is idempotent")
    void clearRemovesStoredEncryptedFile() {
        Path credsPath = tempDir.resolve("postgres-creds.enc");
        EncryptedCredentialsStore store = new EncryptedCredentialsStore(credsPath, newKeyStore());
        PostgresCredentials creds = new PostgresCredentials("localhost", 5432, "market", "user", "pw", "prefer", "public");

        store.save(creds);
        assertThat(Files.exists(credsPath)).isTrue();

        store.clear();
        assertThat(Files.exists(credsPath)).isFalse();
        assertThat(store.load()).isEmpty();

        // Calling clear again when absent succeeds cleanly
        store.clear();
        assertThat(Files.exists(credsPath)).isFalse();
    }

    @Test
    @DisplayName("load() falls back to MARKET_POSTGRES_* env vars when file is absent and prefers file when present")
    void loadFallsBackToEnvVarsAndPrefersFile() {
        Path credsPath = tempDir.resolve("postgres-creds.enc");
        MachineKeyStore keyStore = newKeyStore();
        Map<String, String> env = Map.of(
            "MARKET_POSTGRES_HOST", "env-pg.local",
            "MARKET_POSTGRES_PORT", "5433",
            "MARKET_POSTGRES_DB", "env_db",
            "MARKET_POSTGRES_USER", "env_user",
            "MARKET_POSTGRES_PASSWORD", "env_secret",
            "MARKET_POSTGRES_SSL_MODE", "require",
            "MARKET_POSTGRES_SCHEMA", "analytics"
        );

        EncryptedCredentialsStore envStore = new EncryptedCredentialsStore(credsPath, keyStore, env::get);
        Optional<PostgresCredentials> fromEnv = envStore.load();
        assertThat(fromEnv).contains(new PostgresCredentials(
            "env-pg.local",
            5433,
            "env_db",
            "env_user",
            "env_secret",
            "require",
            "analytics"
        ));

        // Defaults when optional env vars are omitted
        Map<String, String> minimalEnv = Map.of(
            "MARKET_POSTGRES_HOST", "min-pg.local",
            "MARKET_POSTGRES_DB", "min_db",
            "MARKET_POSTGRES_USER", "min_user"
        );
        EncryptedCredentialsStore minimalEnvStore = new EncryptedCredentialsStore(credsPath, keyStore, minimalEnv::get);
        assertThat(minimalEnvStore.load()).contains(new PostgresCredentials(
            "min-pg.local",
            5432,
            "min_db",
            "min_user",
            "",
            "prefer",
            "public"
        ));

        // Empty when neither file nor MARKET_POSTGRES_HOST is present
        EncryptedCredentialsStore emptyStore = new EncryptedCredentialsStore(credsPath, keyStore, Map.<String, String>of()::get);
        assertThat(emptyStore.load()).isEmpty();

        // Invalid MARKET_POSTGRES_PORT fails with IllegalArgumentException
        Map<String, String> badPortEnv = Map.of(
            "MARKET_POSTGRES_HOST", "bad-pg.local",
            "MARKET_POSTGRES_PORT", "not-a-port",
            "MARKET_POSTGRES_DB", "db",
            "MARKET_POSTGRES_USER", "user"
        );
        EncryptedCredentialsStore badPortStore = new EncryptedCredentialsStore(credsPath, keyStore, badPortEnv::get);
        assertThatThrownBy(badPortStore::load)
            .isInstanceOf(IllegalArgumentException.class);

        PostgresCredentials fileCreds = new PostgresCredentials(
            "file-pg.local",
            5432,
            "file_db",
            "file_user",
            "file_secret",
            "prefer",
            "public"
        );
        envStore.save(fileCreds);
        assertThat(envStore.load()).contains(fileCreds);
    }

    @Test
    @DisplayName("Wrong passphrase fails decryption with StorageCryptoException")
    void wrongPassphraseFailsDecryption() {
        Path credsPath = tempDir.resolve("postgres-creds.enc");
        MachineKeyStore writerKeyStore = new MachineKeyStore(tempDir.resolve(".master.key"), "alpha-secret");
        MachineKeyStore wrongKeyStore = new MachineKeyStore(tempDir.resolve(".master.key"), "wrong-secret");

        EncryptedCredentialsStore writer = new EncryptedCredentialsStore(credsPath, writerKeyStore);
        writer.save(new PostgresCredentials("localhost", 5432, "market", "user", "pw", "prefer", "public"));

        EncryptedCredentialsStore reader = new EncryptedCredentialsStore(credsPath, wrongKeyStore);
        assertThatThrownBy(reader::load)
            .isInstanceOf(StorageCryptoException.class);
    }

    private static boolean containsAscii(byte[] haystack, String needle) {
        byte[] needleBytes = needle.getBytes(StandardCharsets.UTF_8);
        if (needleBytes.length == 0 || needleBytes.length > haystack.length) {
            return false;
        }
        outer:
        for (int i = 0; i <= haystack.length - needleBytes.length; i++) {
            for (int j = 0; j < needleBytes.length; j++) {
                if (haystack[i + j] != needleBytes[j]) {
                    continue outer;
                }
            }
            return true;
        }
        return false;
    }
}
