package market.portfolio;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;

import static market.alert.AlertJsonCodec.escapeJson;
import static market.alert.AlertJsonCodec.getDouble;
import static market.alert.AlertJsonCodec.getLong;
import static market.alert.AlertJsonCodec.getString;
import static market.alert.AlertJsonCodec.parseJsonObject;

/**
 * Lightweight, zero-dependency JSON serializer and parser for Portfolio holding lots.
 */
public final class PortfolioJsonCodec {

    private PortfolioJsonCodec() {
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
     * Serializes holding lots into compact API response JSON.
     */
    public static String serializePortfolioResponse(List<HoldingLot> lots) {
        StringBuilder sb = new StringBuilder(256);
        sb.append("{\"lots\":[");
        if (lots != null) {
            for (int i = 0; i < lots.size(); i++) {
                if (i > 0) {
                    sb.append(",");
                }
                sb.append(serializeLot(lots.get(i)));
            }
        }
        sb.append("]}");
        return sb.toString();
    }

    /**
     * Serializes portfolio holding lots to formatted JSON for durable persistence.
     */
    public static String serialize(List<HoldingLot> lots) {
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
        sb.append("  ]\n");
        sb.append("}\n");
        return sb.toString();
    }

    /**
     * Parses JSON string into a list of HoldingLot entries, recovering cleanly from corrupt JSON
     * and skipping malformed individual entries or legacy fields.
     */
    public static List<HoldingLot> deserialize(String json) {
        if (json == null || json.isBlank()) {
            return List.of();
        }

        Map<String, Object> root;
        try {
            root = parseJsonObject(json);
        } catch (Exception ignored) {
            return List.of();
        }
        if (root == null) {
            return List.of();
        }

        return List.copyOf(parseLots(root.get("lots")));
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
}
