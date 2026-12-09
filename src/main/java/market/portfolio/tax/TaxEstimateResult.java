package market.portfolio.tax;

import java.time.LocalDate;
import java.util.List;

/**
 * Aggregated short-term / long-term capital gains and estimated tax breakdown.
 */
public record TaxEstimateResult(
    String countryCode,
    String countryName,
    String symbol,
    String currency,
    String exchangeCountryCode,
    String domicileWarning,
    LocalDate sellDate,
    double sellPrice,
    double requestedQuantity,
    double shortTermQuantity,
    double shortTermAmount,
    double shortTermCost,
    double shortTermGain,
    double shortTermBaseTax,
    double shortTermCess,
    double shortTermTotalTax,
    double longTermQuantity,
    double longTermAmount,
    double longTermCost,
    double longTermGain,
    double longTermExemptionApplied,
    double longTermTaxableGain,
    double longTermBaseTax,
    double longTermCess,
    double longTermTotalTax,
    double totalSellAmount,
    double totalCost,
    double totalGain,
    double totalTax,
    double netProceedsAfterTax,
    List<LotTaxBreakdown> lots
) {
    public TaxEstimateResult {
        lots = lots != null ? List.copyOf(lots) : List.of();
        domicileWarning = domicileWarning != null ? domicileWarning : "";
    }
}
