package market.storage;

import market.alert.AlertJsonCodec;
import market.portfolio.HoldingLot;
import market.portfolio.PortfolioRepository;
import market.storage.crypto.MachineKeyStore;
import market.web.WatchlistRepository;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.nio.file.StandardOpenOption;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.function.Function;

import static market.alert.AlertJsonCodec.escapeJson;
import static market.alert.AlertJsonCodec.getString;

/**
 * Orchestrates durable storage backend selection ({@link StorageMode#LOCAL_ENCRYPTED} vs
 * {@link StorageMode#POSTGRES}), connection testing, encrypted credential persistence,
 * and atomic local-to-PostgreSQL migration.
 */
public class StorageManager implements AutoCloseable {

    public static final Path DEFAULT_MODE_PATH = Path.of("data", "storage-mode.json");
    public static final String ENV_STORAGE_MODE = "MARKET_STORAGE_MODE";
    public static final String PROP_STORAGE_MODE = "market.storage.mode";

    public record StorageStatus(
        StorageMode mode,
        int watchlistCount,
        int lotCount,
        boolean postgresConfigured,
        PostgresCredentials maskedPostgres,
        long lastMigrationEpochMs
    ) {
    }

    public record MigrationResult(
        StorageMode mode,
        MigrationStrategy strategy,
        int watchlistCount,
        int lotCount,
        long migratedAtEpochMs
    ) {
    }

    private record ModeState(StorageMode mode, long lastMigrationEpochMs) {
    }

    private final Path localStorePath;
    private final Path legacyPortfolioPath;
    private final Path modePath;
    private final MachineKeyStore keyStore;
    private final EncryptedCredentialsStore credentialsStore;
    private final Function<PostgresCredentials, MarketStorageBackend> postgresFactory;

    private volatile MarketStorageBackend activeBackend;
    private volatile WatchlistRepository watchlistRepo;
    private volatile PortfolioRepository portfolioRepo;
    private volatile long lastMigrationEpochMs;

    public StorageManager() {
        this(
            EncryptedFileStorageBackend.DEFAULT_STORE_PATH,
            PortfolioRepository.DEFAULT_STORAGE_PATH,
            EncryptedCredentialsStore.DEFAULT_CREDS_PATH,
            DEFAULT_MODE_PATH,
            new MachineKeyStore(),
            PostgresStorageBackend::new
        );
    }

    public StorageManager(
        Path localStorePath,
        Path legacyPortfolioPath,
        Path credsPath,
        Path modePath,
        MachineKeyStore keyStore,
        Function<PostgresCredentials, MarketStorageBackend> postgresFactory
    ) {
        this.localStorePath = Objects.requireNonNull(localStorePath, "localStorePath must not be null");
        this.legacyPortfolioPath = legacyPortfolioPath;
        this.modePath = Objects.requireNonNull(modePath, "modePath must not be null");
        this.keyStore = Objects.requireNonNull(keyStore, "keyStore must not be null");
        this.credentialsStore = new EncryptedCredentialsStore(
            Objects.requireNonNull(credsPath, "credsPath must not be null"),
            keyStore
        );
        this.postgresFactory = Objects.requireNonNull(postgresFactory, "postgresFactory must not be null");

        initializeBackend();
    }

    private void initializeBackend() {
        ModeState persisted = readModeStateIfPresent();
        this.lastMigrationEpochMs = persisted != null ? persisted.lastMigrationEpochMs() : 0L;

        StorageMode bootMode = resolveExplicitModeOverride()
            .orElseGet(() -> persisted != null ? persisted.mode() : StorageMode.LOCAL_ENCRYPTED);

        if (bootMode == StorageMode.POSTGRES) {
            PostgresCredentials creds = credentialsStore.load().orElseThrow(() ->
                new IllegalStateException("PostgreSQL storage mode is configured, but no PostgreSQL credentials were found")
            );
            MarketStorageBackend pgBackend = postgresFactory.apply(creds);
            try {
                pgBackend.testConnection();
            } catch (RuntimeException e) {
                closeQuietly(pgBackend);
                throw e;
            }
            this.activeBackend = pgBackend;
        } else {
            this.activeBackend = new EncryptedFileStorageBackend(localStorePath, legacyPortfolioPath, keyStore);
        }

        if (!Files.exists(modePath)) {
            writeModeState(bootMode, this.lastMigrationEpochMs);
        }
    }

    public synchronized void attachRepositories(WatchlistRepository watchlistRepo, PortfolioRepository portfolioRepo) {
        this.watchlistRepo = watchlistRepo;
        this.portfolioRepo = portfolioRepo;
    }

    public MarketStorageBackend activeBackend() {
        return activeBackend;
    }

    public Optional<PostgresCredentials> loadSavedCredentials() {
        return credentialsStore.load();
    }

    public StorageStatus status() {
        MarketStorageBackend backend = this.activeBackend;
        List<String> watchlist = backend.loadWatchlist();
        List<HoldingLot> lots = backend.loadLots();
        Optional<PostgresCredentials> saved = credentialsStore.load();

        return new StorageStatus(
            backend.mode(),
            watchlist.size(),
            lots.size(),
            saved.isPresent(),
            saved.map(PostgresCredentials::masked).orElse(null),
            lastMigrationEpochMs
        );
    }

    public void testPostgresConnection(PostgresCredentials creds) {
        PostgresCredentials resolved = resolveCredentials(creds);
        MarketStorageBackend pgBackend = postgresFactory.apply(resolved);
        try {
            pgBackend.testConnection();
        } finally {
            closeQuietly(pgBackend);
        }
    }

    public void savePostgresCredentials(PostgresCredentials creds) {
        PostgresCredentials resolved = resolveCredentials(creds);
        credentialsStore.save(resolved);
    }

    public synchronized MigrationResult migrateLocalToPostgres(PostgresCredentials creds, MigrationStrategy strategy) {
        if (strategy == null) {
            throw new IllegalArgumentException("Migration strategy must not be null (expected MERGE or REPLACE)");
        }

        PostgresCredentials resolved = resolveCredentials(creds);

        PortfolioRepository attachedPortfolio = this.portfolioRepo;
        if (attachedPortfolio != null) {
            attachedPortfolio.persistNow();
        }

        List<String> localWatchlist;
        List<HoldingLot> localLots;
        MarketStorageBackend currentBackend = this.activeBackend;
        if (currentBackend instanceof EncryptedFileStorageBackend) {
            localWatchlist = currentBackend.loadWatchlist();
            localLots = currentBackend.loadLots();
        } else {
            try (EncryptedFileStorageBackend localBackup = new EncryptedFileStorageBackend(localStorePath, legacyPortfolioPath, keyStore)) {
                localWatchlist = localBackup.loadWatchlist();
                localLots = localBackup.loadLots();
            }
        }

        MarketStorageBackend pgBackend = postgresFactory.apply(resolved);
        final int finalWatchlistCount;
        final int finalLotCount;
        final long migratedAt;
        try {
            pgBackend.testConnection();

            if (strategy == MigrationStrategy.REPLACE) {
                pgBackend.replaceAll(localWatchlist, localLots);
                finalWatchlistCount = localWatchlist.size();
                finalLotCount = localLots.size();
            } else {
                LinkedHashSet<String> mergedWatchlistSet = new LinkedHashSet<>(pgBackend.loadWatchlist());
                mergedWatchlistSet.addAll(localWatchlist);
                List<String> mergedWatchlist = List.copyOf(mergedWatchlistSet);

                LinkedHashMap<String, HoldingLot> mergedLotsMap = new LinkedHashMap<>();
                for (HoldingLot pgLot : pgBackend.loadLots()) {
                    mergedLotsMap.put(pgLot.id(), pgLot);
                }
                for (HoldingLot localLot : localLots) {
                    mergedLotsMap.put(localLot.id(), localLot);
                }
                List<HoldingLot> mergedLots = List.copyOf(mergedLotsMap.values());

                pgBackend.replaceAll(mergedWatchlist, mergedLots);
                finalWatchlistCount = mergedWatchlist.size();
                finalLotCount = mergedLots.size();
            }

            credentialsStore.save(resolved);
            migratedAt = System.currentTimeMillis();
            writeModeState(StorageMode.POSTGRES, migratedAt);
            this.lastMigrationEpochMs = migratedAt;
        } catch (RuntimeException e) {
            closeQuietly(pgBackend);
            throw e;
        }

        MarketStorageBackend previous = this.activeBackend;
        this.activeBackend = pgBackend;

        WatchlistRepository attachedWatchlist = this.watchlistRepo;
        if (attachedWatchlist != null) {
            attachedWatchlist.swapBackend(pgBackend);
        }
        if (attachedPortfolio != null) {
            attachedPortfolio.swapBackend(pgBackend);
        }
        if (previous != null && previous != pgBackend && previous.mode() == StorageMode.POSTGRES) {
            closeQuietly(previous);
        }

        return new MigrationResult(StorageMode.POSTGRES, strategy, finalWatchlistCount, finalLotCount, migratedAt);
    }

    @Override
    public void close() {
        closeQuietly(activeBackend);
    }

    PostgresCredentials resolveCredentials(PostgresCredentials input) {
        Optional<PostgresCredentials> savedOpt = credentialsStore.load();
        if (input == null) {
            return savedOpt.orElseThrow(() ->
                new IllegalArgumentException("PostgreSQL connection details are required")
            );
        }

        String password = input.password();
        if (password == null || password.isBlank() || PostgresCredentials.MASKED_PASSWORD.equals(password)) {
            if (savedOpt.isPresent() && savedOpt.get().password() != null && !savedOpt.get().password().isBlank()) {
                password = savedOpt.get().password();
            } else {
                throw new IllegalArgumentException("PostgreSQL password is required");
            }
        }

        PostgresCredentials resolved = new PostgresCredentials(
            input.host(),
            input.port(),
            input.database(),
            input.username(),
            password,
            input.sslMode(),
            input.schema()
        );
        resolved.validate();
        return resolved;
    }

    private Optional<StorageMode> resolveExplicitModeOverride() {
        String prop = System.getProperty(PROP_STORAGE_MODE);
        if (prop != null && !prop.isBlank()) {
            return Optional.of(parseStorageMode(prop, PROP_STORAGE_MODE));
        }
        String env = System.getenv(ENV_STORAGE_MODE);
        if (env != null && !env.isBlank()) {
            return Optional.of(parseStorageMode(env, ENV_STORAGE_MODE));
        }
        return Optional.empty();
    }

    private static StorageMode parseStorageMode(String raw, String source) {
        try {
            return StorageMode.valueOf(raw.trim().toUpperCase(Locale.ROOT));
        } catch (IllegalArgumentException e) {
            throw new IllegalArgumentException(
                "Invalid " + source + " '" + raw + "': expected LOCAL_ENCRYPTED or POSTGRES",
                e
            );
        }
    }

    private ModeState readModeStateIfPresent() {
        if (!Files.exists(modePath)) {
            return null;
        }
        try {
            String json = Files.readString(modePath, StandardCharsets.UTF_8);
            Map<String, Object> root = AlertJsonCodec.parseJsonObject(json);
            if (root == null) {
                return null;
            }
            String modeRaw = getString(root, "mode", StorageMode.LOCAL_ENCRYPTED.name());
            StorageMode mode = parseStorageMode(modeRaw, "storage-mode.json");
            long migratedAt = 0L;
            Object ts = root.get("lastMigrationEpochMs");
            if (ts instanceof Number n) {
                migratedAt = n.longValue();
            }
            return new ModeState(mode, migratedAt);
        } catch (IOException e) {
            throw new IllegalStateException("Failed to read storage mode file at " + modePath, e);
        }
    }

    private void writeModeState(StorageMode mode, long migratedAtEpochMs) {
        String json = "{\"mode\":\"" + escapeJson(mode.name())
            + "\",\"lastMigrationEpochMs\":" + migratedAtEpochMs + "}\n";

        Path absoluteMode = modePath.toAbsolutePath();
        Path parent = absoluteMode.getParent();
        try {
            if (parent != null) {
                Files.createDirectories(parent);
            }
            Path fileName = absoluteMode.getFileName();
            String tmpName = (fileName != null ? fileName.toString() : "storage-mode.json") + ".tmp";
            Path tmpPath = absoluteMode.resolveSibling(tmpName);
            try {
                Files.writeString(
                    tmpPath,
                    json,
                    StandardCharsets.UTF_8,
                    StandardOpenOption.CREATE,
                    StandardOpenOption.TRUNCATE_EXISTING,
                    StandardOpenOption.WRITE
                );
                try {
                    Files.move(tmpPath, absoluteMode, StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING);
                } catch (IOException e) {
                    Files.move(tmpPath, absoluteMode, StandardCopyOption.REPLACE_EXISTING);
                }
            } finally {
                Files.deleteIfExists(tmpPath);
            }
        } catch (IOException e) {
            throw new IllegalStateException("Failed to persist storage mode to " + modePath, e);
        }
    }

    private static void closeQuietly(MarketStorageBackend backend) {
        if (backend != null) {
            try {
                backend.close();
            } catch (Exception ignored) {
                // Best-effort cleanup
            }
        }
    }
}
