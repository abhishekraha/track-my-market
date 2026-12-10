package market.storage;

import market.portfolio.HoldingLot;

import java.util.List;

/**
 * Storage contract for persisting the market watchlist and portfolio holding lots.
 * Implementations must be thread-safe and must never execute blocking I/O on Aeron hot-path threads.
 */
public interface MarketStorageBackend extends AutoCloseable {

    StorageMode mode();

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
