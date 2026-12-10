package market.storage;

import market.alert.AlertJsonCodec;
import market.storage.crypto.AesGcmCipher;
import market.storage.crypto.MachineKeyStore;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.nio.file.StandardOpenOption;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.function.Function;

import static market.alert.AlertJsonCodec.escapeJson;
import static market.alert.AlertJsonCodec.getInt;
import static market.alert.AlertJsonCodec.getString;

/**
 * Encrypted local store for {@link PostgresCredentials}.
 * Credentials are stored in an AES-256-GCM encrypted JSON file ({@code data/postgres-creds.enc} by default)
 * with fallback to {@code MARKET_POSTGRES_*} environment variables when no encrypted file exists.
 */
public final class EncryptedCredentialsStore {

    public static final Path DEFAULT_CREDS_PATH = Path.of("data", "postgres-creds.enc");

    public static final String ENV_HOST = "MARKET_POSTGRES_HOST";
    public static final String ENV_PORT = "MARKET_POSTGRES_PORT";
    public static final String ENV_DB = "MARKET_POSTGRES_DB";
    public static final String ENV_USER = "MARKET_POSTGRES_USER";
    public static final String ENV_PASSWORD = "MARKET_POSTGRES_PASSWORD";
    public static final String ENV_SSL_MODE = "MARKET_POSTGRES_SSL_MODE";
    public static final String ENV_SCHEMA = "MARKET_POSTGRES_SCHEMA";

    private final Path credsPath;
    private final MachineKeyStore keyStore;
    private final AesGcmCipher cipher;
    private final Function<String, String> envLookup;
    private final Object lock = new Object();

    public EncryptedCredentialsStore() {
        this(DEFAULT_CREDS_PATH, new MachineKeyStore());
    }

    public EncryptedCredentialsStore(Path credsPath, MachineKeyStore keyStore) {
        this(credsPath, keyStore, new AesGcmCipher(), System::getenv);
    }

    EncryptedCredentialsStore(Path credsPath, MachineKeyStore keyStore, Function<String, String> envLookup) {
        this(credsPath, keyStore, new AesGcmCipher(), envLookup);
    }

    EncryptedCredentialsStore(
        Path credsPath,
        MachineKeyStore keyStore,
        AesGcmCipher cipher,
        Function<String, String> envLookup
    ) {
        this.credsPath = Objects.requireNonNull(credsPath, "credsPath must not be null");
        this.keyStore = Objects.requireNonNull(keyStore, "keyStore must not be null");
        this.cipher = Objects.requireNonNull(cipher, "cipher must not be null");
        this.envLookup = Objects.requireNonNull(envLookup, "envLookup must not be null");
    }

    /**
     * Loads credentials from {@code credsPath} if present, otherwise falls back to {@code MARKET_POSTGRES_*}
     * environment variables when {@code MARKET_POSTGRES_HOST} is non-blank.
     */
    public Optional<PostgresCredentials> load() {
        synchronized (lock) {
            if (Files.exists(credsPath)) {
                return Optional.of(readAndDecrypt(credsPath));
            }
        }
        return loadFromEnv();
    }

    /**
     * Validates, encrypts, and atomically persists PostgreSQL credentials to {@code credsPath}.
     */
    public void save(PostgresCredentials creds) {
        Objects.requireNonNull(creds, "creds must not be null");
        creds.validate();

        String json = serializeCredentials(creds);
        byte[] encrypted = cipher.encrypt(json.getBytes(StandardCharsets.UTF_8), keyStore);

        synchronized (lock) {
            Path absoluteCreds = credsPath.toAbsolutePath();
            Path parent = absoluteCreds.getParent();
            try {
                if (parent != null) {
                    Files.createDirectories(parent);
                }
                Path fileName = absoluteCreds.getFileName();
                String tmpName = (fileName != null ? fileName.toString() : "postgres-creds.enc") + ".tmp";
                Path tmpPath = absoluteCreds.resolveSibling(tmpName);
                try {
                    Files.write(
                        tmpPath,
                        encrypted,
                        StandardOpenOption.CREATE,
                        StandardOpenOption.TRUNCATE_EXISTING,
                        StandardOpenOption.WRITE
                    );
                    try {
                        Files.move(tmpPath, absoluteCreds, StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING);
                    } catch (IOException e) {
                        Files.move(tmpPath, absoluteCreds, StandardCopyOption.REPLACE_EXISTING);
                    }
                } finally {
                    Files.deleteIfExists(tmpPath);
                }
            } catch (IOException e) {
                throw new StorageCryptoException("Failed to persist encrypted PostgreSQL credentials to " + credsPath, e);
            }
        }
    }

    /**
     * Removes the stored encrypted credentials file if it exists.
     */
    public void clear() {
        synchronized (lock) {
            try {
                Files.deleteIfExists(credsPath);
            } catch (IOException e) {
                throw new StorageCryptoException("Failed to clear encrypted PostgreSQL credentials at " + credsPath, e);
            }
        }
    }

    private PostgresCredentials readAndDecrypt(Path path) {
        try {
            byte[] encrypted = Files.readAllBytes(path);
            byte[] plaintext = cipher.decrypt(encrypted, keyStore);
            String json = new String(plaintext, StandardCharsets.UTF_8);
            Map<String, Object> root = AlertJsonCodec.parseJsonObject(json);
            if (root == null) {
                throw new StorageCryptoException("Invalid encrypted PostgreSQL credentials payload");
            }
            PostgresCredentials creds = new PostgresCredentials(
                getString(root, "host", ""),
                getInt(root, "port", PostgresCredentials.DEFAULT_PORT),
                getString(root, "database", ""),
                getString(root, "username", ""),
                getString(root, "password", ""),
                getString(root, "sslMode", PostgresCredentials.DEFAULT_SSL_MODE),
                getString(root, "schema", PostgresCredentials.DEFAULT_SCHEMA)
            );
            creds.validate();
            return creds;
        } catch (IOException e) {
            throw new StorageCryptoException("Failed to read encrypted PostgreSQL credentials from " + path, e);
        }
    }

    private Optional<PostgresCredentials> loadFromEnv() {
        String host = envLookup.apply(ENV_HOST);
        if (host == null || host.isBlank()) {
            return Optional.empty();
        }
        String portRaw = envLookup.apply(ENV_PORT);
        int port = PostgresCredentials.DEFAULT_PORT;
        if (portRaw != null && !portRaw.isBlank()) {
            try {
                port = Integer.parseInt(portRaw.trim());
            } catch (NumberFormatException e) {
                throw new IllegalArgumentException("Invalid " + ENV_PORT + ": " + portRaw, e);
            }
        }

        PostgresCredentials creds = new PostgresCredentials(
            host,
            port,
            envLookup.apply(ENV_DB),
            envLookup.apply(ENV_USER),
            envLookup.apply(ENV_PASSWORD),
            envLookup.apply(ENV_SSL_MODE),
            envLookup.apply(ENV_SCHEMA)
        );
        creds.validate();
        return Optional.of(creds);
    }

    private static String serializeCredentials(PostgresCredentials creds) {
        StringBuilder sb = new StringBuilder(256);
        sb.append("{\"host\":\"").append(escapeJson(creds.host()))
          .append("\",\"port\":").append(creds.port())
          .append(",\"database\":\"").append(escapeJson(creds.database()))
          .append("\",\"username\":\"").append(escapeJson(creds.username()))
          .append("\",\"password\":\"").append(escapeJson(creds.password()))
          .append("\",\"sslMode\":\"").append(escapeJson(creds.sslMode()))
          .append("\",\"schema\":\"").append(escapeJson(creds.schema()))
          .append("\"}");
        return sb.toString();
    }
}
