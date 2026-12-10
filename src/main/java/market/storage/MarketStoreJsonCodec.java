package market.storage;

import market.alert.AlertJsonCodec;
import market.portfolio.HoldingLot;
import market.portfolio.PortfolioJsonCodec;

import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Set;

/**
 * Hand-rolled JSON serializer and deserializer for {@link StoreSnapshot}
 * reusing {@link AlertJsonCodec} and {@link PortfolioJsonCodec}.
 */
public final class MarketStoreJsonCodec {

    private static final int SCHEMA_VERSION = 1;

    private MarketStoreJsonCodec() {
    }

    /**
     * Immutable snapshot of persisted watchlist symbols and portfolio holding lots.
     */
    public record StoreSnapshot(List<String> watchlist, List<HoldingLot> lots) {
        public StoreSnapshot {
            watchlist = normalizeWatchlist(watchlist);
            lots = normalizeLots(lots);
        }
    }

    /**
     * Serializes a {@link StoreSnapshot} into formatted JSON.
     */
    public static String serialize(StoreSnapshot snapshot) {
        StoreSnapshot safe = snapshot != null ? snapshot : new StoreSnapshot(List.of(), List.of());
        return serialize(safe.watchlist(), safe.lots());
    }

    /**
     * Serializes watchlist symbols and holding lots into formatted JSON.
     */
    public static String serialize(List<String> watchlist, List<HoldingLot> lots) {
        List<String> normalizedWatchlist = normalizeWatchlist(watchlist);
        List<HoldingLot> normalizedLots = normalizeLots(lots);

        StringBuilder sb = new StringBuilder(512);
        sb.append("{\n");
        sb.append("  \"version\": ").append(SCHEMA_VERSION).append(",\n");
        sb.append("  \"watchlist\": [");
        if (!normalizedWatchlist.isEmpty()) {
            sb.append("\n");
            for (int i = 0; i < normalizedWatchlist.size(); i++) {
                sb.append("    \"").append(AlertJsonCodec.escapeJson(normalizedWatchlist.get(i))).append("\"");
                if (i < normalizedWatchlist.size() - 1) {
                    sb.append(",");
                }
                sb.append("\n");
            }
            sb.append("  ");
        }
        sb.append("],\n");
        sb.append("  \"lots\": [");
        if (!normalizedLots.isEmpty()) {
            sb.append("\n");
            for (int i = 0; i < normalizedLots.size(); i++) {
                sb.append("    ").append(PortfolioJsonCodec.serializeLot(normalizedLots.get(i)));
                if (i < normalizedLots.size() - 1) {
                    sb.append(",");
                }
                sb.append("\n");
            }
            sb.append("  ");
        }
        sb.append("]\n");
        sb.append("}\n");
        return sb.toString();
    }

    /**
     * Parses JSON into a {@link StoreSnapshot}, recovering cleanly from corrupt or partial JSON.
     */
    public static StoreSnapshot deserialize(String json) {
        if (json == null || json.isBlank()) {
            return new StoreSnapshot(List.of(), List.of());
        }

        Map<String, Object> root;
        try {
            root = AlertJsonCodec.parseJsonObject(json);
        } catch (Exception ignored) {
            return new StoreSnapshot(List.of(), List.of());
        }
        if (root == null) {
            return new StoreSnapshot(List.of(), List.of());
        }

        List<String> watchlist = parseWatchlist(root.get("watchlist"));
        List<HoldingLot> lots = PortfolioJsonCodec.deserialize(json);
        return new StoreSnapshot(watchlist, lots);
    }

    private static List<String> parseWatchlist(Object rawWatchlist) {
        if (!(rawWatchlist instanceof List<?> items)) {
            return List.of();
        }
        List<String> rawStrings = new ArrayList<>(items.size());
        for (Object item : items) {
            if (item instanceof String s) {
                rawStrings.add(s);
            }
        }
        return normalizeWatchlist(rawStrings);
    }

    private static List<String> normalizeWatchlist(List<String> symbols) {
        if (symbols == null || symbols.isEmpty()) {
            return List.of();
        }
        Set<String> deduplicated = new LinkedHashSet<>();
        for (String symbol : symbols) {
            if (symbol == null) {
                continue;
            }
            String trimmed = symbol.trim().toUpperCase(Locale.ROOT);
            if (!trimmed.isEmpty()) {
                deduplicated.add(trimmed);
            }
        }
        return List.copyOf(deduplicated);
    }

    private static List<HoldingLot> normalizeLots(List<HoldingLot> lots) {
        if (lots == null || lots.isEmpty()) {
            return List.of();
        }
        return lots.stream().filter(Objects::nonNull).toList();
    }
}
