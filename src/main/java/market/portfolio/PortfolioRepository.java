package market.portfolio;

import market.provider.MarketDataProvider;
import market.storage.MarketStorageBackend;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.nio.file.StandardOpenOption;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.List;
import java.util.Objects;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.TimeUnit;
import java.util.function.UnaryOperator;

/**
 * Thread-safe repository managing open holding lots
 * with virtual-thread JSON persistence, atomic file replacement, and symbol auto-subscription.
 */
public class PortfolioRepository implements AutoCloseable {

    public static final Path DEFAULT_STORAGE_PATH = Path.of("data", "portfolio.json");

    private final Path storagePath;
    private volatile MarketStorageBackend backend;
    private final ConcurrentHashMap<String, HoldingLot> lots = new ConcurrentHashMap<>();
    private final MarketDataProvider provider;
    private final ExecutorService persistenceExecutor;
    private final Object fileWriteLock = new Object();
    private volatile boolean closing = false;
    private long stateVersion = 0L;
    private long lastWrittenVersion = -1L;

    public PortfolioRepository() {
        this(DEFAULT_STORAGE_PATH, null);
    }

    public PortfolioRepository(Path storagePath) {
        this(storagePath, null);
    }

    public PortfolioRepository(Path storagePath, MarketDataProvider provider) {
        this.storagePath = Objects.requireNonNull(storagePath, "storagePath must not be null");
        this.backend = null;
        this.provider = provider;
        this.persistenceExecutor = createPersistenceExecutor();

        loadFromFile();
    }

    public PortfolioRepository(MarketStorageBackend backend, MarketDataProvider provider) {
        this.storagePath = null;
        this.backend = Objects.requireNonNull(backend, "backend must not be null");
        this.provider = provider;
        this.persistenceExecutor = createPersistenceExecutor();

        loadFromBackend();
    }

    private static ExecutorService createPersistenceExecutor() {
        return Executors.newSingleThreadExecutor(r -> {
            Thread t = Thread.ofVirtual().unstarted(r);
            t.setName("PortfolioRepo-Persistence");
            return t;
        });
    }

    /**
     * Adds a holding lot, ensures its symbol is subscribed if a provider is configured,
     * and schedules asynchronous persistence.
     */
    public synchronized void addLot(HoldingLot lot) {
        Objects.requireNonNull(lot, "lot must not be null");
        lots.put(lot.id(), lot);
        stateVersion++;
        ensureSubscribed(lot.symbol());
        MarketStorageBackend activeBackend = this.backend;
        if (activeBackend != null) {
            submitBackendTask(() -> activeBackend.upsertLot(lot));
        } else {
            persistAsync();
        }
    }

    /**
     * Retrieves a holding lot by ID, or null if not found.
     */
    public HoldingLot getLot(String id) {
        if (id == null) {
            return null;
        }
        return lots.get(id);
    }

    /**
     * Replaces an existing holding lot, ensures symbol subscription,
     * and schedules asynchronous persistence.
     *
     * @throws IllegalArgumentException if no lot exists with the given ID
     */
    public synchronized void updateLot(HoldingLot updated) {
        Objects.requireNonNull(updated, "updated must not be null");
        updateLot(updated.id(), existing -> updated);
    }

    /**
     * Atomically updates an existing holding lot by ID using a merge function under repository synchronization.
     *
     * @throws IllegalArgumentException if the lot does not exist or ID is invalid
     */
    public synchronized HoldingLot updateLot(String id, UnaryOperator<HoldingLot> updater) {
        if (id == null || id.isBlank()) {
            throw new IllegalArgumentException("id must not be blank");
        }
        Objects.requireNonNull(updater, "updater must not be null");
        HoldingLot existing = lots.get(id);
        if (existing == null) {
            throw new IllegalArgumentException("Holding lot not found: " + id);
        }
        HoldingLot updated = Objects.requireNonNull(updater.apply(existing), "updated lot must not be null");
        if (!id.equals(updated.id())) {
            throw new IllegalArgumentException("Updated lot ID mismatch: expected " + id + ", got " + updated.id());
        }
        lots.put(id, updated);
        stateVersion++;
        ensureSubscribed(updated.symbol());
        MarketStorageBackend activeBackend = this.backend;
        if (activeBackend != null) {
            submitBackendTask(() -> activeBackend.upsertLot(updated));
        } else {
            persistAsync();
        }
        return updated;
    }

    /**
     * Deletes a holding lot by ID.
     *
     * @return true if a lot was removed
     */
    public synchronized boolean deleteLot(String id) {
        if (id == null) {
            return false;
        }
        boolean removed = lots.remove(id) != null;
        if (removed) {
            stateVersion++;
            MarketStorageBackend activeBackend = this.backend;
            if (activeBackend != null) {
                submitBackendTask(() -> activeBackend.deleteLot(id));
            } else {
                persistAsync();
            }
        }
        return removed;
    }

    /**
     * Returns all open holding lots sorted by createdAtEpochMs descending, tie-breaking by id.
     */
    public List<HoldingLot> getAllLots() {
        List<HoldingLot> all = new ArrayList<>(lots.values());
        all.sort(Comparator.comparingLong(HoldingLot::createdAtEpochMs).reversed().thenComparing(HoldingLot::id));
        return Collections.unmodifiableList(all);
    }

    /**
     * Switches the active {@link MarketStorageBackend} after flushing pending writes
     * and reloads holding lots from the new backend.
     */
    public synchronized void swapBackend(MarketStorageBackend newBackend) {
        Objects.requireNonNull(newBackend, "newBackend must not be null");
        if (this.backend != null) {
            flushPendingBackendTasks();
        }
        this.backend = newBackend;
        loadFromBackend();
    }

    /**
     * Schedules asynchronous persistence on the virtual-thread executor.
     */
    public void persistAsync() {
        if (backend != null) {
            return;
        }
        if (!closing && !persistenceExecutor.isShutdown()) {
            try {
                persistenceExecutor.submit(this::persistNow);
            } catch (RejectedExecutionException ignored) {
                // Shutdown raced with async persistence submission; flushAndClose() performs a final persistNow().
            }
        }
    }

    /**
     * Snapshots portfolio state under repository lock and writes atomically to disk under fileWriteLock
     * so disk I/O does not block in-memory lot operations, or flushes pending backend writes.
     */
    public void persistNow() {
        if (backend != null) {
            flushPendingBackendTasks();
            return;
        }
        if (storagePath == null) {
            return;
        }
        final long version;
        final String json;
        synchronized (this) {
            version = stateVersion;
            json = PortfolioJsonCodec.serialize(getAllLots());
        }

        synchronized (fileWriteLock) {
            if (version <= lastWrittenVersion && Files.exists(storagePath)) {
                return;
            }
            try {
                Path parent = storagePath.getParent();
                if (parent != null && !Files.exists(parent)) {
                    Files.createDirectories(parent);
                }

                Path fileName = storagePath.getFileName();
                String tmpName = (fileName != null ? fileName.toString() : "portfolio.json") + ".tmp";
                Path tmpPath = storagePath.resolveSibling(tmpName);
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
                        Files.move(tmpPath, storagePath, StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING);
                    } catch (IOException e) {
                        Files.move(tmpPath, storagePath, StandardCopyOption.REPLACE_EXISTING);
                    }
                    lastWrittenVersion = version;
                } finally {
                    Files.deleteIfExists(tmpPath);
                }
            } catch (IOException e) {
                System.err.println("[PortfolioRepository] Failed to persist portfolio to " + storagePath + ": " + e.getMessage());
            }
        }
    }

    /**
     * Loads portfolio state from storagePath if it exists, subscribing any held symbols.
     */
    public synchronized void loadFromFile() {
        if (storagePath == null) {
            if (backend != null) {
                loadFromBackend();
            }
            return;
        }
        if (!Files.exists(storagePath)) {
            return;
        }

        try {
            String json = Files.readString(storagePath, StandardCharsets.UTF_8);
            List<HoldingLot> loadedLots = PortfolioJsonCodec.deserialize(json);

            lots.clear();
            for (HoldingLot lot : loadedLots) {
                lots.put(lot.id(), lot);
                ensureSubscribed(lot.symbol());
            }
            stateVersion++;
        } catch (Exception e) {
            System.err.println("[PortfolioRepository] Failed to load portfolio from " + storagePath + ": " + e.getMessage());
        }
    }

    private synchronized void loadFromBackend() {
        MarketStorageBackend activeBackend = this.backend;
        if (activeBackend == null) {
            return;
        }
        try {
            List<HoldingLot> loadedLots = activeBackend.loadLots();
            lots.clear();
            if (loadedLots != null) {
                for (HoldingLot lot : loadedLots) {
                    lots.put(lot.id(), lot);
                    ensureSubscribed(lot.symbol());
                }
            }
            stateVersion++;
        } catch (Exception e) {
            System.err.println("[PortfolioRepository] Failed to load portfolio from backend: " + e.getMessage());
        }
    }

    private void submitBackendTask(Runnable task) {
        if (!closing && !persistenceExecutor.isShutdown()) {
            try {
                persistenceExecutor.submit(() -> {
                    try {
                        task.run();
                    } catch (Exception e) {
                        System.err.println("[PortfolioRepository] Failed to persist portfolio change to backend: " + e.getMessage());
                    }
                });
            } catch (RejectedExecutionException ignored) {
                // Shutdown raced with async persistence submission; flushAndClose() awaits pending tasks.
            }
        }
    }

    private void flushPendingBackendTasks() {
        if (persistenceExecutor.isShutdown()) {
            return;
        }
        try {
            Future<?> barrier = persistenceExecutor.submit(() -> {});
            barrier.get(5, TimeUnit.SECONDS);
        } catch (RejectedExecutionException ignored) {
            // Shutdown raced with flush.
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        } catch (Exception e) {
            System.err.println("[PortfolioRepository] Failed waiting for backend persistence flush: " + e.getMessage());
        }
    }

    private void ensureSubscribed(String symbol) {
        if (provider != null && symbol != null && !symbol.isBlank()) {
            List<String> current = provider.getSubscribedSymbols();
            if (current == null || !current.contains(symbol)) {
                provider.subscribe(List.of(symbol));
            }
        }
    }

    /**
     * Drains pending asynchronous persistence tasks and performs a final synchronous flush.
     */
    public void flushAndClose() {
        closing = true;
        persistenceExecutor.shutdown();
        try {
            if (!persistenceExecutor.awaitTermination(2, TimeUnit.SECONDS)) {
                persistenceExecutor.shutdownNow();
            }
        } catch (InterruptedException e) {
            persistenceExecutor.shutdownNow();
            Thread.currentThread().interrupt();
        }
        persistNow();
    }

    @Override
    public void close() {
        flushAndClose();
    }
}
