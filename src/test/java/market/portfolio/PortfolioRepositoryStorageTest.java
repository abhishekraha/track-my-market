package market.portfolio;

import market.provider.MarketDataProvider;
import market.provider.RawMarketQuote;
import market.storage.MarketStorageBackend;
import market.storage.StorageMode;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.function.Consumer;

import static org.assertj.core.api.Assertions.assertThat;

class PortfolioRepositoryStorageTest {

    @Test
    @DisplayName("Loads initial lots from MarketStorageBackend and auto-subscribes held symbols")
    void loadsInitialLotsAndAutoSubscribes() {
        HoldingLot existing = new HoldingLot("lot-1", "RELIANCE.NS", 5.0, 1400.0, "2026-10-15", "core", 100L, 100L);
        InMemoryStorageBackend backend = new InMemoryStorageBackend(List.of(existing));
        StubMarketDataProvider provider = new StubMarketDataProvider();

        try (PortfolioRepository repo = new PortfolioRepository(backend, provider)) {
            assertThat(repo.getAllLots()).containsExactly(existing);
            assertThat(provider.getSubscribedSymbols()).containsExactly("RELIANCE.NS");
        }
    }

    @Test
    @DisplayName("Persists addLot, updateLot, and deleteLot through MarketStorageBackend")
    void persistsCrudThroughStorageBackend() {
        InMemoryStorageBackend backend = new InMemoryStorageBackend(List.of());
        StubMarketDataProvider provider = new StubMarketDataProvider();

        HoldingLot lot1 = new HoldingLot("lot-1", "TCS.NS", 3.0, 3500.0, "2026-10-10", "first", 100L, 100L);
        HoldingLot updatedLot1 = new HoldingLot("lot-1", "TCS.NS", 4.0, 3550.0, "2026-10-10", "edited", 100L, 200L);

        try (PortfolioRepository repo = new PortfolioRepository(backend, provider)) {
            repo.addLot(lot1);
            repo.persistNow();
            assertThat(backend.loadLots()).containsExactly(lot1);
            assertThat(provider.getSubscribedSymbols()).containsExactly("TCS.NS");

            repo.updateLot(updatedLot1);
            repo.persistNow();
            assertThat(backend.loadLots()).containsExactly(updatedLot1);

            assertThat(repo.deleteLot("lot-1")).isTrue();
            repo.persistNow();
            assertThat(backend.loadLots()).isEmpty();
        }
    }

    @Test
    @DisplayName("swapBackend switches the active backend for subsequent persistence")
    void swapBackendSwitchesActiveBackend() {
        InMemoryStorageBackend backend1 = new InMemoryStorageBackend(List.of());
        InMemoryStorageBackend backend2 = new InMemoryStorageBackend(List.of());
        StubMarketDataProvider provider = new StubMarketDataProvider();

        HoldingLot lot1 = new HoldingLot("lot-1", "INFY.NS", 2.0, 1500.0, "2026-10-11", "one", 100L, 100L);
        HoldingLot lot2 = new HoldingLot("lot-2", "AAPL", 1.0, 220.0, "2026-10-12", "two", 200L, 200L);

        try (PortfolioRepository repo = new PortfolioRepository(backend1, provider)) {
            repo.addLot(lot1);
            repo.persistNow();
            assertThat(backend1.loadLots()).containsExactly(lot1);

            repo.swapBackend(backend2);
            repo.addLot(lot2);
            repo.persistNow();

            assertThat(backend1.loadLots()).containsExactly(lot1);
            assertThat(backend2.loadLots()).containsExactly(lot2);
        }
    }

    @Test
    @DisplayName("swapBackend reloads lots from the new backend and auto-subscribes their symbols")
    void swapBackendReloadsLotsAndSubscribesSymbols() {
        HoldingLot localLot = new HoldingLot("lot-local", "INFY.NS", 2.0, 1500.0, "2026-10-11", "local", 100L, 100L);
        HoldingLot remoteLot = new HoldingLot("lot-remote", "MSFT", 3.0, 410.0, "2026-10-12", "remote", 200L, 200L);

        InMemoryStorageBackend backend1 = new InMemoryStorageBackend(List.of(localLot));
        InMemoryStorageBackend backend2 = new InMemoryStorageBackend(List.of(remoteLot));
        StubMarketDataProvider provider = new StubMarketDataProvider();

        try (PortfolioRepository repo = new PortfolioRepository(backend1, provider)) {
            assertThat(repo.getAllLots()).containsExactly(localLot);
            assertThat(provider.getSubscribedSymbols()).containsExactly("INFY.NS");

            repo.swapBackend(backend2);

            assertThat(repo.getAllLots()).containsExactly(remoteLot);
            assertThat(provider.getSubscribedSymbols()).containsExactlyInAnyOrder("INFY.NS", "MSFT");
        }
    }

    private static final class StubMarketDataProvider implements MarketDataProvider {
        private final Set<String> subscribed = new LinkedHashSet<>();

        @Override
        public void start() {
        }

        @Override
        public void stop() {
        }

        @Override
        public synchronized void subscribe(List<String> symbols) {
            subscribed.addAll(symbols);
        }

        @Override
        public synchronized List<String> getSubscribedSymbols() {
            return List.copyOf(subscribed);
        }

        @Override
        public void registerTickListener(Consumer<RawMarketQuote> listener) {
        }
    }

    private static final class InMemoryStorageBackend implements MarketStorageBackend {
        private final Map<String, HoldingLot> lots = new LinkedHashMap<>();

        InMemoryStorageBackend(List<HoldingLot> initialLots) {
            for (HoldingLot lot : initialLots) {
                lots.put(lot.id(), lot);
            }
        }

        @Override
        public StorageMode mode() {
            return StorageMode.LOCAL_ENCRYPTED;
        }

        @Override
        public List<String> loadWatchlist() {
            return List.of();
        }

        @Override
        public void addWatchlistSymbol(String symbol) {
        }

        @Override
        public void removeWatchlistSymbol(String symbol) {
        }

        @Override
        public void saveWatchlist(List<String> symbols) {
        }

        @Override
        public synchronized List<HoldingLot> loadLots() {
            return new ArrayList<>(lots.values());
        }

        @Override
        public synchronized void upsertLot(HoldingLot lot) {
            lots.put(lot.id(), lot);
        }

        @Override
        public synchronized boolean deleteLot(String id) {
            return lots.remove(id) != null;
        }

        @Override
        public void replaceAll(List<String> watchlist, List<HoldingLot> lots) {
        }

        @Override
        public void testConnection() {
        }

        @Override
        public void close() {
        }
    }
}
