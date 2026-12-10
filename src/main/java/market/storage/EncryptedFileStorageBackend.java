package market.storage;

import market.portfolio.HoldingLot;
import market.portfolio.PortfolioJsonCodec;
import market.storage.MarketStoreJsonCodec.StoreSnapshot;
import market.storage.crypto.AesGcmCipher;
import market.storage.crypto.MachineKeyStore;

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
import java.util.Set;

/**
 * Local encrypted file implementation of {@link MarketStorageBackend}.
 * Stores watchlist symbols and holding lots in an AES-256-GCM encrypted JSON snapshot
 * using atomic temporary-file replacement.
 */
public final class EncryptedFileStorageBackend implements MarketStorageBackend {

    public static final Path DEFAULT_STORE_PATH = Path.of("data", "market-store.enc");

    private final Path storePath;
    private final Path legacyPortfolioPath;
    private final MachineKeyStore keyStore;
    private final AesGcmCipher cipher;
    private final boolean existedOnStartup;
    private final Object lock = new Object();
    private final LinkedHashSet<String> watchlist = new LinkedHashSet<>();
    private final LinkedHashMap<String, HoldingLot> lots = new LinkedHashMap<>();

    public EncryptedFileStorageBackend(Path storePath, Path legacyPortfolioPath, MachineKeyStore keyStore) {
        this(storePath, legacyPortfolioPath, keyStore, new AesGcmCipher());
    }

    EncryptedFileStorageBackend(
        Path storePath,
        Path legacyPortfolioPath,
        MachineKeyStore keyStore,
        AesGcmCipher cipher
    ) {
        this.storePath = Objects.requireNonNull(storePath, "storePath must not be null");
        this.legacyPortfolioPath = legacyPortfolioPath;
        this.keyStore = Objects.requireNonNull(keyStore, "keyStore must not be null");
        this.cipher = Objects.requireNonNull(cipher, "cipher must not be null");
        this.existedOnStartup = Files.exists(this.storePath);
        loadInitialState();
    }

    @Override
    public StorageMode mode() {
        return StorageMode.LOCAL_ENCRYPTED;
    }

    @Override
    public boolean isWatchlistInitialized() {
        return existedOnStartup || Files.exists(storePath);
    }

    @Override
    public List<String> loadWatchlist() {
        synchronized (lock) {
            return List.copyOf(watchlist);
        }
    }

    @Override
    public void addWatchlistSymbol(String symbol) {
        String normalized = normalizeRequiredSymbol(symbol);
        synchronized (lock) {
            if (watchlist.contains(normalized)) {
                return;
            }
            LinkedHashSet<String> nextWatchlist = new LinkedHashSet<>(watchlist);
            nextWatchlist.add(normalized);
            persistSnapshotLocked(nextWatchlist, lots);
            watchlist.clear();
            watchlist.addAll(nextWatchlist);
        }
    }

    @Override
    public void removeWatchlistSymbol(String symbol) {
        String normalized = normalizeRequiredSymbol(symbol);
        synchronized (lock) {
            if (!watchlist.contains(normalized)) {
                return;
            }
            LinkedHashSet<String> nextWatchlist = new LinkedHashSet<>(watchlist);
            nextWatchlist.remove(normalized);
            persistSnapshotLocked(nextWatchlist, lots);
            watchlist.clear();
            watchlist.addAll(nextWatchlist);
        }
    }

    @Override
    public void saveWatchlist(List<String> symbols) {
        LinkedHashSet<String> nextWatchlist = normalizeSymbolSet(symbols);
        synchronized (lock) {
            persistSnapshotLocked(nextWatchlist, lots);
            watchlist.clear();
            watchlist.addAll(nextWatchlist);
        }
    }

    @Override
    public List<HoldingLot> loadLots() {
        synchronized (lock) {
            return List.copyOf(lots.values());
        }
    }

    @Override
    public void upsertLot(HoldingLot lot) {
        validateLot(lot);
        synchronized (lock) {
            LinkedHashMap<String, HoldingLot> nextLots = new LinkedHashMap<>(lots);
            nextLots.put(lot.id(), lot);
            persistSnapshotLocked(watchlist, nextLots);
            lots.clear();
            lots.putAll(nextLots);
        }
    }

    @Override
    public boolean deleteLot(String id) {
        if (id == null || id.isBlank()) {
            return false;
        }
        synchronized (lock) {
            if (!lots.containsKey(id)) {
                return false;
            }
            LinkedHashMap<String, HoldingLot> nextLots = new LinkedHashMap<>(lots);
            nextLots.remove(id);
            persistSnapshotLocked(watchlist, nextLots);
            lots.clear();
            lots.putAll(nextLots);
            return true;
        }
    }

    @Override
    public void replaceAll(List<String> newWatchlist, List<HoldingLot> newLots) {
        LinkedHashSet<String> nextWatchlist = normalizeSymbolSet(newWatchlist);
        LinkedHashMap<String, HoldingLot> nextLots = new LinkedHashMap<>();
        if (newLots != null) {
            for (HoldingLot lot : newLots) {
                if (lot != null) {
                    validateLot(lot);
                    nextLots.put(lot.id(), lot);
                }
            }
        }
        synchronized (lock) {
            persistSnapshotLocked(nextWatchlist, nextLots);
            watchlist.clear();
            watchlist.addAll(nextWatchlist);
            lots.clear();
            lots.putAll(nextLots);
        }
    }

    @Override
    public void testConnection() {
        keyStore.resolveKey(new byte[16]);

        Path absoluteStore = storePath.toAbsolutePath();
        Path parent = absoluteStore.getParent();
        if (parent != null) {
            if (Files.exists(parent) && !Files.isDirectory(parent)) {
                throw new StorageCryptoException("Store parent path is not a directory: " + parent);
            }
            try {
                Files.createDirectories(parent);
            } catch (IOException e) {
                throw new StorageCryptoException("Failed to create store directory: " + parent, e);
            }
            if (!Files.isWritable(parent)) {
                throw new StorageCryptoException("Store directory is not writable: " + parent);
            }
        }

        synchronized (lock) {
            if (Files.exists(absoluteStore)) {
                if (!Files.isRegularFile(absoluteStore) || !Files.isReadable(absoluteStore) || !Files.isWritable(absoluteStore)) {
                    throw new StorageCryptoException("Encrypted store file is not readable/writable: " + absoluteStore);
                }
                readAndDecryptStore(absoluteStore);
            }
        }
    }

    @Override
    public void close() {
        // Synchronous atomic writes require no background drain.
    }

    private void loadInitialState() {
        synchronized (lock) {
            if (Files.exists(storePath)) {
                StoreSnapshot snapshot = readAndDecryptStore(storePath);
                watchlist.clear();
                watchlist.addAll(snapshot.watchlist());
                lots.clear();
                for (HoldingLot lot : snapshot.lots()) {
                    lots.put(lot.id(), lot);
                }
                return;
            }

            if (legacyPortfolioPath != null && Files.exists(legacyPortfolioPath)) {
                try {
                    String legacyJson = Files.readString(legacyPortfolioPath, StandardCharsets.UTF_8);
                    List<HoldingLot> legacyLots = PortfolioJsonCodec.deserialize(legacyJson);
                    LinkedHashMap<String, HoldingLot> importedLots = new LinkedHashMap<>();
                    for (HoldingLot lot : legacyLots) {
                        importedLots.put(lot.id(), lot);
                    }
                    persistSnapshotLocked(watchlist, importedLots);
                    lots.clear();
                    lots.putAll(importedLots);
                } catch (IOException e) {
                    throw new StorageCryptoException("Failed to import legacy portfolio file: " + legacyPortfolioPath, e);
                }
            }
        }
    }

    private StoreSnapshot readAndDecryptStore(Path path) {
        try {
            byte[] encrypted = Files.readAllBytes(path);
            byte[] plaintext = cipher.decrypt(encrypted, keyStore);
            String json = new String(plaintext, StandardCharsets.UTF_8);
            return MarketStoreJsonCodec.deserialize(json);
        } catch (IOException e) {
            throw new StorageCryptoException("Failed to read encrypted store file: " + path, e);
        }
    }

    private void persistSnapshotLocked(Set<String> targetWatchlist, Map<String, HoldingLot> targetLots) {
        String json = MarketStoreJsonCodec.serialize(List.copyOf(targetWatchlist), List.copyOf(targetLots.values()));
        byte[] encrypted = cipher.encrypt(json.getBytes(StandardCharsets.UTF_8), keyStore);

        Path absoluteStore = storePath.toAbsolutePath();
        Path parent = absoluteStore.getParent();
        try {
            if (parent != null) {
                Files.createDirectories(parent);
            }
            Path fileName = absoluteStore.getFileName();
            String tmpName = (fileName != null ? fileName.toString() : "market-store.enc") + ".tmp";
            Path tmpPath = absoluteStore.resolveSibling(tmpName);
            try {
                Files.write(
                    tmpPath,
                    encrypted,
                    StandardOpenOption.CREATE,
                    StandardOpenOption.TRUNCATE_EXISTING,
                    StandardOpenOption.WRITE
                );
                try {
                    Files.move(tmpPath, absoluteStore, StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING);
                } catch (IOException e) {
                    Files.move(tmpPath, absoluteStore, StandardCopyOption.REPLACE_EXISTING);
                }
            } finally {
                Files.deleteIfExists(tmpPath);
            }
        } catch (IOException e) {
            throw new StorageCryptoException("Failed to persist encrypted store to " + storePath, e);
        }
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
}
