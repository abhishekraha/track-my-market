package market.web;

import market.provider.MarketDataProvider;
import market.storage.MarketStorageBackend;

import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Objects;

/**
 * Thread-safe repository managing persisted watchlist symbols and synchronizing
 * changes with {@link MarketStorageBackend} and {@link MarketDataProvider}.
 */
public class WatchlistRepository {

    private final MarketDataProvider provider;
    private final LinkedHashSet<String> symbols = new LinkedHashSet<>();
    private volatile MarketStorageBackend backend;

    public WatchlistRepository(
        MarketStorageBackend backend,
        MarketDataProvider provider,
        List<String> defaultSymbols
    ) {
        this.backend = Objects.requireNonNull(backend, "backend must not be null");
        this.provider = Objects.requireNonNull(provider, "provider must not be null");
        initialize(defaultSymbols);
    }

    private synchronized void initialize(List<String> defaultSymbols) {
        List<String> loaded = backend.loadWatchlist();
        if (loaded != null) {
            for (String s : loaded) {
                if (s != null && !s.isBlank()) {
                    symbols.add(normalizeSymbol(s));
                }
            }
        }

        if (symbols.isEmpty() && !backend.isWatchlistInitialized() && defaultSymbols != null && !defaultSymbols.isEmpty()) {
            for (String s : defaultSymbols) {
                if (s != null && !s.isBlank()) {
                    symbols.add(normalizeSymbol(s));
                }
            }
            if (!symbols.isEmpty()) {
                backend.saveWatchlist(List.copyOf(symbols));
            }
        }

        if (!symbols.isEmpty()) {
            provider.subscribe(List.copyOf(symbols));
        }
    }

    public synchronized List<String> getSymbols() {
        return List.copyOf(symbols);
    }

    public synchronized void addSymbol(String symbol) {
        String normalized = normalizeSymbol(symbol);
        backend.addWatchlistSymbol(normalized);
        symbols.add(normalized);
        provider.subscribe(List.of(normalized));
    }

    public synchronized void removeSymbol(String symbol) {
        String normalized = normalizeSymbol(symbol);
        backend.removeWatchlistSymbol(normalized);
        symbols.remove(normalized);
        provider.unsubscribe(normalized);
    }

    public synchronized void swapBackend(MarketStorageBackend newBackend) {
        Objects.requireNonNull(newBackend, "newBackend must not be null");
        this.backend = newBackend;

        LinkedHashSet<String> reloaded = new LinkedHashSet<>();
        List<String> loaded = newBackend.loadWatchlist();
        if (loaded != null) {
            for (String s : loaded) {
                if (s != null && !s.isBlank()) {
                    reloaded.add(normalizeSymbol(s));
                }
            }
        }

        for (String existing : symbols) {
            if (!reloaded.contains(existing)) {
                provider.unsubscribe(existing);
            }
        }

        symbols.clear();
        symbols.addAll(reloaded);

        if (!symbols.isEmpty()) {
            provider.subscribe(List.copyOf(symbols));
        }
    }

    public MarketStorageBackend getBackend() {
        return backend;
    }

    private static String normalizeSymbol(String symbol) {
        if (symbol == null || symbol.isBlank()) {
            throw new IllegalArgumentException("Symbol must not be null or empty");
        }
        return symbol.trim().toUpperCase(Locale.ROOT);
    }
}
