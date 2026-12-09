package market.portfolio;

import market.provider.MarketDataProvider;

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
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ConcurrentLinkedDeque;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;

/**
 * Thread-safe repository managing open holding lots and realized trades
 * with virtual-thread JSON persistence, atomic file replacement, and symbol auto-subscription.
 */
public class PortfolioRepository implements AutoCloseable {

    public static final Path DEFAULT_STORAGE_PATH = Path.of("data", "portfolio.json");
    public static final int MAX_REALIZED_HISTORY = 500;

    private static final double QUANTITY_EPSILON = 1e-9;

    /**
     * Outcome of an atomic lot sell operation containing the generated realized trade
     * and the updated remaining lot (or null if the lot was fully closed).
     */
    public record SellResult(RealizedTrade trade, HoldingLot remainingLot) {}

    private final Path storagePath;
    private final ConcurrentHashMap<String, HoldingLot> lots = new ConcurrentHashMap<>();
    private final ConcurrentLinkedDeque<RealizedTrade> realizedTrades = new ConcurrentLinkedDeque<>();
    private final MarketDataProvider provider;
    private final ExecutorService persistenceExecutor;

    public PortfolioRepository() {
        this(DEFAULT_STORAGE_PATH, null);
    }

    public PortfolioRepository(Path storagePath) {
        this(storagePath, null);
    }

    public PortfolioRepository(Path storagePath, MarketDataProvider provider) {
        this.storagePath = Objects.requireNonNull(storagePath, "storagePath must not be null");
        this.provider = provider;
        this.persistenceExecutor = Executors.newSingleThreadExecutor(r -> {
            Thread t = Thread.ofVirtual().unstarted(r);
            t.setName("PortfolioRepo-Persistence");
            return t;
        });

        loadFromFile();
    }

    /**
     * Adds a holding lot, ensures its symbol is subscribed if a provider is configured,
     * and schedules asynchronous persistence.
     */
    public synchronized void addLot(HoldingLot lot) {
        Objects.requireNonNull(lot, "lot must not be null");
        lots.put(lot.id(), lot);
        ensureSubscribed(lot.symbol());
        persistAsync();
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
     * Replaces an existing holding lot (or stores it by ID), ensures symbol subscription,
     * and schedules asynchronous persistence.
     */
    public synchronized void updateLot(HoldingLot updated) {
        if (updated == null) {
            return;
        }
        lots.put(updated.id(), updated);
        ensureSubscribed(updated.symbol());
        persistAsync();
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
            persistAsync();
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
     * Atomically sells part or all of an open holding lot, creating a realized trade record
     * and updating or removing the source lot.
     */
    public synchronized SellResult sellLot(String lotId, double sellQuantity, double sellPrice, String sellDate) {
        if (lotId == null || lotId.isBlank()) {
            throw new IllegalArgumentException("lotId must not be blank");
        }
        HoldingLot lot = lots.get(lotId);
        if (lot == null) {
            throw new IllegalArgumentException("Holding lot not found: " + lotId);
        }
        if (!Double.isFinite(sellQuantity) || sellQuantity <= 0) {
            throw new IllegalArgumentException("Sell quantity must be positive");
        }
        if (!Double.isFinite(sellPrice) || sellPrice <= 0) {
            throw new IllegalArgumentException("Sell price must be positive");
        }
        if (sellQuantity > lot.quantity() + QUANTITY_EPSILON) {
            throw new IllegalArgumentException(
                "Sell quantity " + sellQuantity + " exceeds available lot quantity " + lot.quantity()
            );
        }

        double remaining = lot.quantity() - sellQuantity;
        double soldQty = remaining <= QUANTITY_EPSILON ? lot.quantity() : sellQuantity;
        long nowMs = System.currentTimeMillis();

        HoldingLot remainingLot;
        if (remaining <= QUANTITY_EPSILON) {
            lots.remove(lotId);
            remainingLot = null;
        } else {
            remainingLot = new HoldingLot(
                lot.id(),
                lot.symbol(),
                remaining,
                lot.buyPrice(),
                lot.buyDate(),
                lot.notes(),
                lot.createdAtEpochMs(),
                nowMs
            );
            lots.put(lotId, remainingLot);
        }

        double realizedPnl = (sellPrice - lot.buyPrice()) * soldQty;
        double realizedPnlPct = lot.buyPrice() > 0
            ? ((sellPrice - lot.buyPrice()) / lot.buyPrice()) * 100.0
            : 0.0;

        RealizedTrade trade = new RealizedTrade(
            UUID.randomUUID().toString(),
            lot.id(),
            lot.symbol(),
            soldQty,
            lot.buyPrice(),
            lot.buyDate(),
            sellPrice,
            sellDate != null ? sellDate : "",
            realizedPnl,
            realizedPnlPct,
            nowMs
        );

        realizedTrades.addFirst(trade);
        while (realizedTrades.size() > MAX_REALIZED_HISTORY) {
            realizedTrades.pollLast();
        }

        persistAsync();
        return new SellResult(trade, remainingLot);
    }

    /**
     * Returns realized trade history in newest-first order, capped at MAX_REALIZED_HISTORY.
     */
    public List<RealizedTrade> getRealizedTrades() {
        return Collections.unmodifiableList(new ArrayList<>(realizedTrades));
    }

    /**
     * Deletes a realized trade record by ID.
     *
     * @return true if a trade was removed
     */
    public synchronized boolean deleteRealizedTrade(String id) {
        if (id == null) {
            return false;
        }
        boolean removed = realizedTrades.removeIf(trade -> id.equals(trade.id()));
        if (removed) {
            persistAsync();
        }
        return removed;
    }

    /**
     * Schedules asynchronous persistence on the virtual-thread executor.
     */
    public void persistAsync() {
        if (!persistenceExecutor.isShutdown()) {
            persistenceExecutor.submit(this::persistNow);
        }
    }

    /**
     * Synchronously writes portfolio state to a sibling temp file and atomically replaces storagePath.
     */
    public synchronized void persistNow() {
        try {
            Path parent = storagePath.getParent();
            if (parent != null && !Files.exists(parent)) {
                Files.createDirectories(parent);
            }

            String json = PortfolioJsonCodec.serialize(getAllLots(), getRealizedTrades());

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
            } finally {
                Files.deleteIfExists(tmpPath);
            }
        } catch (IOException e) {
            System.err.println("[PortfolioRepository] Failed to persist portfolio to " + storagePath + ": " + e.getMessage());
        }
    }

    /**
     * Loads portfolio state from storagePath if it exists, subscribing any held symbols.
     */
    public synchronized void loadFromFile() {
        if (!Files.exists(storagePath)) {
            return;
        }

        try {
            String json = Files.readString(storagePath, StandardCharsets.UTF_8);
            PortfolioJsonCodec.Snapshot snapshot = PortfolioJsonCodec.deserialize(json);

            lots.clear();
            if (snapshot.lots() != null) {
                for (HoldingLot lot : snapshot.lots()) {
                    lots.put(lot.id(), lot);
                    ensureSubscribed(lot.symbol());
                }
            }

            realizedTrades.clear();
            if (snapshot.realizedTrades() != null) {
                for (RealizedTrade trade : snapshot.realizedTrades()) {
                    if (realizedTrades.size() < MAX_REALIZED_HISTORY) {
                        realizedTrades.add(trade);
                    }
                }
            }
        } catch (Exception e) {
            System.err.println("[PortfolioRepository] Failed to load portfolio from " + storagePath + ": " + e.getMessage());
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
