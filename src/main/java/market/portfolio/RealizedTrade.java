package market.portfolio;

import java.util.Objects;

/**
 * Represents a realized P&L record generated when part or all of a holding lot is sold.
 *
 * @param id               unique realized trade identifier
 * @param lotId            identifier of the source holding lot
 * @param symbol           market ticker symbol
 * @param quantity         quantity sold in this trade
 * @param buyPrice         original purchase price per unit from the lot
 * @param buyDate          original purchase date from the lot
 * @param sellPrice        execution sell price per unit
 * @param sellDate         sell date (ISO-8601 date string)
 * @param realizedPnl      realized profit or loss in currency units
 * @param realizedPnlPct   realized profit or loss percentage
 * @param closedAtEpochMs  close timestamp in epoch milliseconds
 */
public record RealizedTrade(
    String id,
    String lotId,
    String symbol,
    double quantity,
    double buyPrice,
    String buyDate,
    double sellPrice,
    String sellDate,
    double realizedPnl,
    double realizedPnlPct,
    long closedAtEpochMs
) {
    public RealizedTrade {
        Objects.requireNonNull(id, "id must not be null");
        Objects.requireNonNull(symbol, "symbol must not be null");
        lotId = lotId != null ? lotId : "";
        buyDate = buyDate != null ? buyDate : "";
        sellDate = sellDate != null ? sellDate : "";
    }
}
