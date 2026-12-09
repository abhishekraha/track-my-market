package market.portfolio;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.function.Function;

import static market.alert.AlertJsonCodec.escapeJson;
import static market.alert.AlertJsonCodec.getDouble;
import static market.alert.AlertJsonCodec.getLong;
import static market.alert.AlertJsonCodec.getString;
import static market.alert.AlertJsonCodec.parseJsonObject;

/**
 * Lightweight, zero-dependency JSON serializer and parser for Portfolio domain models.
 */
public final class PortfolioJsonCodec {

    private PortfolioJsonCodec() {
    }

    /**
     * Immutable deserialized portfolio state containing open lots and realized trades.
     */
    public record Snapshot(
        List<HoldingLot> lots,
        List<RealizedTrade> realizedTrades
    ) {
        public Snapshot {
            lots = lots != null ? List.copyOf(lots) : List.of();
            realizedTrades = realizedTrades != null ? List.copyOf(realizedTrades) : List.of();
        }
    }

    /**
     * Serializes a single HoldingLot into compact API JSON with full numeric precision.
     */
    public static String serializeLot(HoldingLot lot) {
        if (lot == null) {
            return "null";
        }
        StringBuilder sb = new StringBuilder(192);
        sb.append("{\"id\":\"").append(escapeJson(lot.id()))
          .append("\",\"symbol\":\"").append(escapeJson(lot.symbol()))
          .append("\",\"quantity\":").append(lot.quantity())
          .append(",\"buyPrice\":").append(lot.buyPrice())
          .append(",\"buyDate\":\"").append(escapeJson(lot.buyDate()))
          .append("\",\"notes\":\"").append(escapeJson(lot.notes()))
          .append("\",\"createdAtEpochMs\":").append(lot.createdAtEpochMs())
          .append(",\"updatedAtEpochMs\":").append(lot.updatedAtEpochMs())
          .append("}");
        return sb.toString();
    }

    /**
     * Serializes a single RealizedTrade into compact API JSON with full numeric precision.
     */
    public static String serializeRealizedTrade(RealizedTrade trade) {
        if (trade == null) {
            return "null";
        }
        StringBuilder sb = new StringBuilder(256);
        sb.append("{\"id\":\"").append(escapeJson(trade.id()))
          .append("\",\"lotId\":\"").append(escapeJson(trade.lotId()))
          .append("\",\"symbol\":\"").append(escapeJson(trade.symbol()))
          .append("\",\"quantity\":").append(trade.quantity())
          .append(",\"buyPrice\":").append(trade.buyPrice())
          .append(",\"buyDate\":\"").append(escapeJson(trade.buyDate()))
          .append("\",\"sellPrice\":").append(trade.sellPrice())
          .append(",\"sellDate\":\"").append(escapeJson(trade.sellDate()))
          .append("\",\"realizedPnl\":").append(trade.realizedPnl())
          .append(",\"realizedPnlPct\":").append(trade.realizedPnlPct())
          .append(",\"closedAtEpochMs\":").append(trade.closedAtEpochMs())
          .append("}");
        return sb.toString();
    }

    /**
     * Serializes lots and realized trades into compact API response JSON.
     */
    public static String serializePortfolioResponse(List<HoldingLot> lots, List<RealizedTrade> realizedTrades) {
        StringBuilder sb = new StringBuilder(512);
        sb.append("{\"lots\":");
        appendJsonArray(sb, lots, PortfolioJsonCodec::serializeLot);
        sb.append(",\"realizedTrades\":");
        appendJsonArray(sb, realizedTrades, PortfolioJsonCodec::serializeRealizedTrade);
        sb.append("}");
        return sb.toString();
    }

    /**
     * Serializes portfolio state to formatted JSON for durable persistence.
     */
    public static String serialize(List<HoldingLot> lots, List<RealizedTrade> realizedTrades) {
        StringBuilder sb = new StringBuilder(512);
        sb.append("{\n");

        sb.append("  \"lots\": [\n");
        if (lots != null) {
            for (int i = 0; i < lots.size(); i++) {
                HoldingLot lot = lots.get(i);
                sb.append("    {\n");
                sb.append("      \"id\": \"").append(escapeJson(lot.id())).append("\",\n");
                sb.append("      \"symbol\": \"").append(escapeJson(lot.symbol())).append("\",\n");
                sb.append("      \"quantity\": ").append(lot.quantity()).append(",\n");
                sb.append("      \"buyPrice\": ").append(lot.buyPrice()).append(",\n");
                sb.append("      \"buyDate\": \"").append(escapeJson(lot.buyDate())).append("\",\n");
                sb.append("      \"notes\": \"").append(escapeJson(lot.notes())).append("\",\n");
                sb.append("      \"createdAtEpochMs\": ").append(lot.createdAtEpochMs()).append(",\n");
                sb.append("      \"updatedAtEpochMs\": ").append(lot.updatedAtEpochMs()).append("\n");
                sb.append("    }").append(i < lots.size() - 1 ? "," : "").append("\n");
            }
        }
        sb.append("  ],\n");

        sb.append("  \"realizedTrades\": [\n");
        if (realizedTrades != null) {
            for (int i = 0; i < realizedTrades.size(); i++) {
                RealizedTrade trade = realizedTrades.get(i);
                sb.append("    {\n");
                sb.append("      \"id\": \"").append(escapeJson(trade.id())).append("\",\n");
                sb.append("      \"lotId\": \"").append(escapeJson(trade.lotId())).append("\",\n");
                sb.append("      \"symbol\": \"").append(escapeJson(trade.symbol())).append("\",\n");
                sb.append("      \"quantity\": ").append(trade.quantity()).append(",\n");
                sb.append("      \"buyPrice\": ").append(trade.buyPrice()).append(",\n");
                sb.append("      \"buyDate\": \"").append(escapeJson(trade.buyDate())).append("\",\n");
                sb.append("      \"sellPrice\": ").append(trade.sellPrice()).append(",\n");
                sb.append("      \"sellDate\": \"").append(escapeJson(trade.sellDate())).append("\",\n");
                sb.append("      \"realizedPnl\": ").append(trade.realizedPnl()).append(",\n");
                sb.append("      \"realizedPnlPct\": ").append(trade.realizedPnlPct()).append(",\n");
                sb.append("      \"closedAtEpochMs\": ").append(trade.closedAtEpochMs()).append("\n");
                sb.append("    }").append(i < realizedTrades.size() - 1 ? "," : "").append("\n");
            }
        }
        sb.append("  ]\n");

        sb.append("}\n");
        return sb.toString();
    }

    /**
     * Parses JSON string into a Snapshot, recovering cleanly from corrupt JSON and skipping malformed entries.
     */
    public static Snapshot deserialize(String json) {
        if (json == null || json.isBlank()) {
            return new Snapshot(List.of(), List.of());
        }

        Map<String, Object> root;
        try {
            root = parseJsonObject(json);
        } catch (Exception ignored) {
            return new Snapshot(List.of(), List.of());
        }
        if (root == null) {
            return new Snapshot(List.of(), List.of());
        }

        List<HoldingLot> lots = parseLots(root.get("lots"));
        List<RealizedTrade> realizedTrades = parseRealizedTrades(root.get("realizedTrades"));
        return new Snapshot(lots, realizedTrades);
    }

    private static List<HoldingLot> parseLots(Object lotsObj) {
        List<HoldingLot> lots = new ArrayList<>();
        if (!(lotsObj instanceof List<?> rawList)) {
            return lots;
        }
        for (Object item : rawList) {
            if (!(item instanceof Map<?, ?> map)) {
                continue;
            }
            try {
                String id = getString(map, "id", "");
                String symbol = getString(map, "symbol", "");
                double quantity = getDouble(map, "quantity", 0.0);
                double buyPrice = getDouble(map, "buyPrice", 0.0);
                String buyDate = getString(map, "buyDate", "");
                String notes = getString(map, "notes", "");
                long createdAtEpochMs = getLong(map, "createdAtEpochMs", 0L);
                long updatedAtEpochMs = getLong(map, "updatedAtEpochMs", 0L);

                if (!id.isBlank() && !symbol.isBlank()
                    && Double.isFinite(quantity) && quantity > 0
                    && Double.isFinite(buyPrice) && buyPrice > 0) {
                    lots.add(new HoldingLot(id, symbol, quantity, buyPrice, buyDate, notes, createdAtEpochMs, updatedAtEpochMs));
                }
            } catch (Exception ignored) {
                // Skip malformed individual lot
            }
        }
        return lots;
    }

    private static List<RealizedTrade> parseRealizedTrades(Object tradesObj) {
        List<RealizedTrade> trades = new ArrayList<>();
        if (!(tradesObj instanceof List<?> rawList)) {
            return trades;
        }
        for (Object item : rawList) {
            if (!(item instanceof Map<?, ?> map)) {
                continue;
            }
            try {
                String id = getString(map, "id", "");
                String lotId = getString(map, "lotId", "");
                String symbol = getString(map, "symbol", "");
                double quantity = getDouble(map, "quantity", 0.0);
                double buyPrice = getDouble(map, "buyPrice", 0.0);
                String buyDate = getString(map, "buyDate", "");
                double sellPrice = getDouble(map, "sellPrice", 0.0);
                String sellDate = getString(map, "sellDate", "");
                double realizedPnl = getDouble(map, "realizedPnl", 0.0);
                double realizedPnlPct = getDouble(map, "realizedPnlPct", 0.0);
                long closedAtEpochMs = getLong(map, "closedAtEpochMs", 0L);

                if (!id.isBlank() && !symbol.isBlank()
                    && Double.isFinite(quantity) && quantity > 0
                    && Double.isFinite(buyPrice) && buyPrice > 0
                    && Double.isFinite(sellPrice) && sellPrice > 0
                    && Double.isFinite(realizedPnl)
                    && Double.isFinite(realizedPnlPct)) {
                    trades.add(new RealizedTrade(
                        id, lotId, symbol, quantity, buyPrice, buyDate,
                        sellPrice, sellDate, realizedPnl, realizedPnlPct, closedAtEpochMs
                    ));
                }
            } catch (Exception ignored) {
                // Skip malformed individual realized trade
            }
        }
        return trades;
    }

    private static <T> void appendJsonArray(StringBuilder sb, List<T> items, Function<T, String> serializer) {
        sb.append("[");
        if (items != null) {
            for (int i = 0; i < items.size(); i++) {
                if (i > 0) {
                    sb.append(",");
                }
                sb.append(serializer.apply(items.get(i)));
            }
        }
        sb.append("]");
    }
}
