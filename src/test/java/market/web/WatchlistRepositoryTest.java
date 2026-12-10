package market.web;

import market.portfolio.HoldingLot;
import market.provider.MarketDataProvider;
import market.provider.RawMarketQuote;
import market.storage.MarketStorageBackend;
import market.storage.StorageMode;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;
import java.util.function.Consumer;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class WatchlistRepositoryTest {

    @Test
    @DisplayName("Loads persisted symbols on startup and subscribes provider without overwriting with defaults")
    void loadsPersistedSymbolsWithoutOverwritingWithDefaults() {
        InMemoryStorageBackend backend = new InMemoryStorageBackend(List.of("INFY.NS", "TCS.NS"));
        StubMarketDataProvider provider = new StubMarketDataProvider();

        WatchlistRepository repo = new WatchlistRepository(backend, provider, List.of("RELIANCE.NS", "AAPL"));

        assertThat(repo.getSymbols()).containsExactly("INFY.NS", "TCS.NS");
        assertThat(provider.getSubscribedSymbols()).containsExactly("INFY.NS", "TCS.NS");
        assertThat(backend.saveWatchlistCalls).isZero();
    }

    @Test
    @DisplayName("Seeds normalized deduplicated default symbols when persisted watchlist is empty")
    void seedsDefaultSymbolsWhenPersistedWatchlistIsEmpty() {
        InMemoryStorageBackend backend = new InMemoryStorageBackend(List.of());
        StubMarketDataProvider provider = new StubMarketDataProvider();

        WatchlistRepository repo = new WatchlistRepository(
            backend,
            provider,
            List.of(" reliance.ns ", "AAPL", "RELIANCE.NS", "  ")
        );

        assertThat(repo.getSymbols()).containsExactly("RELIANCE.NS", "AAPL");
        assertThat(provider.getSubscribedSymbols()).containsExactly("RELIANCE.NS", "AAPL");
        assertThat(backend.loadWatchlist()).containsExactly("RELIANCE.NS", "AAPL");
        assertThat(backend.saveWatchlistCalls).isEqualTo(1);
    }

    @Test
    @DisplayName("Does not re-seed default symbols when backend watchlist was already initialized and emptied")
    void doesNotReseedDefaultSymbolsWhenAlreadyInitialized() {
        InMemoryStorageBackend backend = new InMemoryStorageBackend(List.of(), true);
        StubMarketDataProvider provider = new StubMarketDataProvider();

        WatchlistRepository repo = new WatchlistRepository(
            backend,
            provider,
            List.of("RELIANCE.NS", "TCS.NS")
        );

        assertThat(repo.getSymbols()).isEmpty();
        assertThat(provider.getSubscribedSymbols()).isEmpty();
        assertThat(backend.loadWatchlist()).isEmpty();
        assertThat(backend.saveWatchlistCalls).isZero();
    }

    @Test
    @DisplayName("addSymbol and removeSymbol normalize, persist to backend, and update provider")
    void addAndRemoveSymbolPersistAndUpdateProvider() {
        InMemoryStorageBackend backend = new InMemoryStorageBackend(List.of("TCS.NS"));
        StubMarketDataProvider provider = new StubMarketDataProvider();
        WatchlistRepository repo = new WatchlistRepository(backend, provider, List.of());

        repo.addSymbol("  infy.ns ");
        assertThat(repo.getSymbols()).containsExactly("TCS.NS", "INFY.NS");
        assertThat(backend.loadWatchlist()).containsExactly("TCS.NS", "INFY.NS");
        assertThat(provider.getSubscribedSymbols()).containsExactly("TCS.NS", "INFY.NS");

        repo.removeSymbol(" tcs.ns ");
        assertThat(repo.getSymbols()).containsExactly("INFY.NS");
        assertThat(backend.loadWatchlist()).containsExactly("INFY.NS");
        assertThat(provider.getSubscribedSymbols()).containsExactly("INFY.NS");
    }

    @Test
    @DisplayName("swapBackend switches active backend, reloads symbols, and updates provider")
    void swapBackendSwitchesBackendAndReloadsSymbols() {
        InMemoryStorageBackend backend1 = new InMemoryStorageBackend(List.of("TCS.NS", "INFY.NS"));
        InMemoryStorageBackend backend2 = new InMemoryStorageBackend(List.of("AAPL", "MSFT"));
        StubMarketDataProvider provider = new StubMarketDataProvider();

        WatchlistRepository repo = new WatchlistRepository(backend1, provider, List.of());
        assertThat(repo.getBackend()).isSameAs(backend1);

        repo.swapBackend(backend2);

        assertThat(repo.getBackend()).isSameAs(backend2);
        assertThat(repo.getSymbols()).containsExactly("AAPL", "MSFT");
        assertThat(provider.getSubscribedSymbols()).containsExactly("AAPL", "MSFT");

        repo.addSymbol("NVDA");
        assertThat(backend2.loadWatchlist()).containsExactly("AAPL", "MSFT", "NVDA");
        assertThat(backend1.loadWatchlist()).containsExactly("TCS.NS", "INFY.NS");
    }

    @Test
    @DisplayName("DynamicWatchlistController delegates to WatchlistRepository when configured")
    void dynamicWatchlistControllerDelegatesToWatchlistRepository() {
        InMemoryStorageBackend backend = new InMemoryStorageBackend(List.of("RELIANCE.NS"));
        StubMarketDataProvider provider = new StubMarketDataProvider();
        WatchlistRepository repo = new WatchlistRepository(backend, provider, List.of());

        DynamicWatchlistController controller = new DynamicWatchlistController(provider, repo);

        assertThat(controller.handleGetSymbolsJson()).isEqualTo("[\"RELIANCE.NS\"]");

        String afterAdd = controller.handleAddSymbolJson("{\"symbol\":\" tcs.ns \"}");
        assertThat(afterAdd).isEqualTo("[\"RELIANCE.NS\",\"TCS.NS\"]");
        assertThat(backend.loadWatchlist()).containsExactly("RELIANCE.NS", "TCS.NS");

        String afterRemove = controller.handleRemoveSymbolJson("RELIANCE.NS");
        assertThat(afterRemove).isEqualTo("[\"TCS.NS\"]");
        assertThat(backend.loadWatchlist()).containsExactly("TCS.NS");
    }

    @Test
    @DisplayName("Rejects null/blank symbols")
    void rejectsBlankSymbols() {
        InMemoryStorageBackend backend = new InMemoryStorageBackend(List.of());
        StubMarketDataProvider provider = new StubMarketDataProvider();
        WatchlistRepository repo = new WatchlistRepository(backend, provider, List.of());

        assertThatThrownBy(() -> repo.addSymbol("  "))
            .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> repo.removeSymbol(null))
            .isInstanceOf(IllegalArgumentException.class);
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
        public synchronized void unsubscribe(String symbol) {
            subscribed.remove(symbol);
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
        private final List<String> watchlist = new ArrayList<>();
        private final boolean watchlistInitialized;
        private int saveWatchlistCalls = 0;

        InMemoryStorageBackend(List<String> initialWatchlist) {
            this(initialWatchlist, false);
        }

        InMemoryStorageBackend(List<String> initialWatchlist, boolean watchlistInitialized) {
            this.watchlist.addAll(initialWatchlist);
            this.watchlistInitialized = watchlistInitialized;
        }

        @Override
        public boolean isWatchlistInitialized() {
            return watchlistInitialized;
        }

        @Override
        public StorageMode mode() {
            return StorageMode.LOCAL_ENCRYPTED;
        }

        @Override
        public synchronized List<String> loadWatchlist() {
            return Collections.unmodifiableList(new ArrayList<>(watchlist));
        }

        @Override
        public synchronized void addWatchlistSymbol(String symbol) {
            if (!watchlist.contains(symbol)) {
                watchlist.add(symbol);
            }
        }

        @Override
        public synchronized void removeWatchlistSymbol(String symbol) {
            watchlist.remove(symbol);
        }

        @Override
        public synchronized void saveWatchlist(List<String> symbols) {
            saveWatchlistCalls++;
            watchlist.clear();
            watchlist.addAll(symbols);
        }

        @Override
        public List<HoldingLot> loadLots() {
            return List.of();
        }

        @Override
        public void upsertLot(HoldingLot lot) {
        }

        @Override
        public boolean deleteLot(String id) {
            return false;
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
