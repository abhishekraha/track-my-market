package market.portfolio;

import java.util.Objects;

/**
 * Represents an open portfolio holding lot purchased at a specific price and date.
 *
 * @param id               unique lot identifier
 * @param symbol           market ticker symbol (e.g. "RELIANCE.NS", "AAPL")
 * @param quantity         remaining open quantity (must be positive)
 * @param buyPrice         purchase price per unit
 * @param buyDate          purchase date (ISO-8601 date string, e.g. "2026-10-01")
 * @param notes            optional user notes (normalized to empty string when null)
 * @param createdAtEpochMs creation timestamp in epoch milliseconds
 * @param updatedAtEpochMs last update timestamp in epoch milliseconds
 */
public record HoldingLot(
    String id,
    String symbol,
    double quantity,
    double buyPrice,
    String buyDate,
    String notes,
    long createdAtEpochMs,
    long updatedAtEpochMs
) {
    public HoldingLot {
        Objects.requireNonNull(id, "id must not be null");
        Objects.requireNonNull(symbol, "symbol must not be null");
        buyDate = buyDate != null ? buyDate : "";
        notes = notes != null ? notes : "";
    }
}
