package market.portfolio.tax;

import market.portfolio.HoldingLot;

import java.time.LocalDate;
import java.util.List;
import java.util.Objects;

/**
 * Input request for simulating capital gains tax on a stock or specific holding lot.
 */
public record TaxEstimateRequest(
    String countryCode,
    String symbol,
    List<HoldingLot> lots,
    double sellPrice,
    LocalDate sellDate,
    double sellQuantity,
    boolean applyExemption,
    boolean includeCess
) {
    public TaxEstimateRequest {
        countryCode = Objects.requireNonNull(countryCode, "countryCode must not be null");
        symbol = Objects.requireNonNull(symbol, "symbol must not be null");
        lots = lots != null ? List.copyOf(lots) : List.of();
        sellDate = Objects.requireNonNull(sellDate, "sellDate must not be null");
    }
}
