package market.portfolio;

import market.alert.AlertJsonCodec;

import java.time.LocalDate;
import java.time.format.DateTimeParseException;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.UUID;
import java.util.regex.Pattern;

/**
 * REST controller implementing business logic, validation, and JSON handling for:
 * - Querying open holding lots and realized trade history (/api/portfolio)
 * - Creating holding lots with auto-subscription (/api/portfolio/lots/create)
 * - Updating existing holding lots (/api/portfolio/lots/update)
 * - Selling part or all of a holding lot (/api/portfolio/lots/sell)
 * - Deleting holding lots (/api/portfolio/lots/delete)
 * - Deleting realized trade history records (/api/portfolio/realized/delete)
 */
public class PortfolioController {

    private static final Pattern VALID_SYMBOL_PATTERN = Pattern.compile("^[A-Z0-9_.-]+$");

    private final PortfolioRepository repository;

    public PortfolioController(PortfolioRepository repository) {
        this.repository = Objects.requireNonNull(repository, "repository must not be null");
    }

    public PortfolioRepository getRepository() {
        return repository;
    }

    /**
     * Handles GET /api/portfolio
     *
     * @return JSON response containing open lots and realized trades
     */
    public String handleGetPortfolioJson() {
        return PortfolioJsonCodec.serializePortfolioResponse(
            repository.getAllLots(),
            repository.getRealizedTrades()
        );
    }

    /**
     * Handles POST /api/portfolio/lots/create
     *
     * @param bodyJson JSON request payload
     * @return JSON response containing created holding lot
     */
    public String handleCreateLotJson(String bodyJson) {
        Map<String, Object> map = parseBody(bodyJson);

        String symbol = validateSymbol(AlertJsonCodec.getString(map, "symbol", null));
        double buyPrice = parseRequiredPositiveDouble(map, "buyPrice", "Buy price");
        double quantity = parseOptionalPositiveDouble(map, "quantity", 1.0, "Quantity");
        String buyDate = parseOptionalIsoDate(map, "buyDate", LocalDate.now().toString());
        String notes = AlertJsonCodec.getString(map, "notes", "");

        long nowMs = System.currentTimeMillis();
        HoldingLot lot = new HoldingLot(
            UUID.randomUUID().toString(),
            symbol,
            quantity,
            buyPrice,
            buyDate,
            notes,
            nowMs,
            nowMs
        );

        repository.addLot(lot);
        return "{\"success\":true,\"lot\":" + PortfolioJsonCodec.serializeLot(lot) + "}";
    }

    /**
     * Handles POST /api/portfolio/lots/update
     *
     * @param bodyJson JSON request payload
     * @return JSON response containing updated holding lot
     */
    public String handleUpdateLotJson(String bodyJson) {
        Map<String, Object> map = parseBody(bodyJson);

        String id = requireId(map);
        HoldingLot existing = repository.getLot(id);
        if (existing == null) {
            throw new IllegalArgumentException("Holding lot not found: " + id);
        }

        String symbol = (map.containsKey("symbol") && map.get("symbol") != null)
            ? validateSymbol(AlertJsonCodec.getString(map, "symbol", null))
            : existing.symbol();
        double quantity = parseOptionalPositiveDouble(map, "quantity", existing.quantity(), "Quantity");
        double buyPrice = parseOptionalPositiveDouble(map, "buyPrice", existing.buyPrice(), "Buy price");
        String buyDate = parseOptionalIsoDate(map, "buyDate", existing.buyDate());
        String notes = map.containsKey("notes")
            ? AlertJsonCodec.getString(map, "notes", "")
            : existing.notes();

        HoldingLot updated = new HoldingLot(
            existing.id(),
            symbol,
            quantity,
            buyPrice,
            buyDate,
            notes,
            existing.createdAtEpochMs(),
            System.currentTimeMillis()
        );

        repository.updateLot(updated);
        return "{\"success\":true,\"lot\":" + PortfolioJsonCodec.serializeLot(updated) + "}";
    }

    /**
     * Handles POST /api/portfolio/lots/sell
     *
     * @param bodyJson JSON request payload
     * @return JSON response containing generated realized trade and remaining lot (or null)
     */
    public String handleSellLotJson(String bodyJson) {
        Map<String, Object> map = parseBody(bodyJson);

        String id = requireId(map);
        HoldingLot existing = repository.getLot(id);
        if (existing == null) {
            throw new IllegalArgumentException("Holding lot not found: " + id);
        }

        double sellPrice = parseRequiredPositiveDouble(map, "sellPrice", "Sell price");
        double sellQuantity = parseOptionalPositiveDouble(map, "quantity", existing.quantity(), "Sell quantity");
        String sellDate = parseOptionalIsoDate(map, "sellDate", LocalDate.now().toString());

        PortfolioRepository.SellResult result = repository.sellLot(id, sellQuantity, sellPrice, sellDate);
        return "{\"success\":true,\"realizedTrade\":"
            + PortfolioJsonCodec.serializeRealizedTrade(result.trade())
            + ",\"remainingLot\":"
            + PortfolioJsonCodec.serializeLot(result.remainingLot())
            + "}";
    }

    /**
     * Handles POST /api/portfolio/lots/delete
     *
     * @param bodyJson JSON request payload
     * @return JSON response confirming deletion
     */
    public String handleDeleteLotJson(String bodyJson) {
        Map<String, Object> map = parseBody(bodyJson);
        String id = requireId(map);
        boolean deleted = repository.deleteLot(id);
        return "{\"success\":" + deleted + ",\"deletedId\":\"" + AlertJsonCodec.escapeJson(id) + "\"}";
    }

    /**
     * Handles POST /api/portfolio/realized/delete
     *
     * @param bodyJson JSON request payload
     * @return JSON response confirming deletion
     */
    public String handleDeleteRealizedJson(String bodyJson) {
        Map<String, Object> map = parseBody(bodyJson);
        String id = requireId(map);
        boolean deleted = repository.deleteRealizedTrade(id);
        return "{\"success\":" + deleted + ",\"deletedId\":\"" + AlertJsonCodec.escapeJson(id) + "\"}";
    }

    private static Map<String, Object> parseBody(String bodyJson) {
        if (bodyJson == null || bodyJson.isBlank()) {
            throw new IllegalArgumentException("Request body must not be empty");
        }
        Map<String, Object> map = AlertJsonCodec.parseJsonObject(bodyJson);
        if (map == null) {
            throw new IllegalArgumentException("Invalid JSON payload");
        }
        return map;
    }

    private static String requireId(Map<String, Object> map) {
        String id = AlertJsonCodec.getString(map, "id", null);
        if (id == null || id.isBlank()) {
            throw new IllegalArgumentException("Missing required parameter: id");
        }
        return id.trim();
    }

    private static String validateSymbol(String rawSymbol) {
        if (rawSymbol == null || rawSymbol.isBlank()) {
            throw new IllegalArgumentException("Missing required parameter: symbol");
        }
        String symbol = rawSymbol.trim().toUpperCase(Locale.ROOT);
        if (!VALID_SYMBOL_PATTERN.matcher(symbol).matches()) {
            throw new IllegalArgumentException("Invalid symbol format: " + symbol);
        }
        return symbol;
    }

    private static double parseRequiredPositiveDouble(Map<String, Object> map, String key, String fieldName) {
        Object val = map.get(key);
        if (val == null || (val instanceof String s && s.isBlank())) {
            throw new IllegalArgumentException("Missing required parameter: " + key);
        }
        return parsePositiveDoubleValue(val, fieldName);
    }

    private static double parseOptionalPositiveDouble(
        Map<String, Object> map,
        String key,
        double defaultValue,
        String fieldName
    ) {
        Object val = map.get(key);
        if (val == null || (val instanceof String s && s.isBlank())) {
            return defaultValue;
        }
        return parsePositiveDoubleValue(val, fieldName);
    }

    private static double parsePositiveDoubleValue(Object val, String fieldName) {
        double parsed;
        if (val instanceof Number n) {
            parsed = n.doubleValue();
        } else if (val instanceof String s) {
            try {
                parsed = Double.parseDouble(s.trim());
            } catch (NumberFormatException e) {
                throw new IllegalArgumentException(fieldName + " must be a valid positive number");
            }
        } else {
            throw new IllegalArgumentException(fieldName + " must be a valid positive number");
        }
        if (!Double.isFinite(parsed) || parsed <= 0.0) {
            throw new IllegalArgumentException(fieldName + " must be a positive number");
        }
        return parsed;
    }

    private static String parseOptionalIsoDate(Map<String, Object> map, String key, String defaultDate) {
        Object val = map.get(key);
        if (val == null) {
            return defaultDate;
        }
        if (!(val instanceof String raw)) {
            throw new IllegalArgumentException("Invalid " + key + " format; expected YYYY-MM-DD");
        }
        if (raw.isBlank()) {
            return defaultDate;
        }
        String trimmed = raw.trim();
        try {
            return LocalDate.parse(trimmed).toString();
        } catch (DateTimeParseException e) {
            throw new IllegalArgumentException("Invalid " + key + ": " + trimmed + ". Expected YYYY-MM-DD.");
        }
    }
}
