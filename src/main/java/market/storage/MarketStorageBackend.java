package market.storage;

import market.portfolio.HoldingLot;

import java.util.List;

/**
 * Storage contract for persisting the market watchlist and portfolio holding lots.
 * Implementations must be thread-safe and must never execute blocking I/O on Aeron hot-path threads.
 */
public interface MarketStorageBackend extends AutoCloseable {

    StorageMode mode();

    /**
     * Returns true if this backend already has persisted state (even if the watchlist is empty),
     * so startup does not re-seed default symbols after a user intentionally cleared their watchlist.
     */
    default boolean isWatchlistInitialized() {
        return false;
    }

    List<String> loadWatchlist();

    void addWatchlistSymbol(String symbol);

    void removeWatchlistSymbol(String symbol);

    void saveWatchlist(List<String> symbols);

    List<HoldingLot> loadLots();

    void upsertLot(HoldingLot lot);

    boolean deleteLot(String id);

    void replaceAll(List<String> watchlist, List<HoldingLot> lots);

    void testConnection();

    @Override
    void close();
}
