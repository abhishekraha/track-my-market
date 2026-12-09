package market.portfolio.tax;

import java.time.LocalDate;
import java.util.List;

/**
 * Aggregated short-term / long-term capital gains, net payout after tax,
 * domestic vs foreign asset rule application, and LTCG wait projection.
 */
public record TaxEstimateResult(
    String countryCode,
    String countryName,
    String symbol,
    String currency,
    String exchangeCountryCode,
    boolean foreignAsset,
    String appliedRuleSummary,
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
    double shortTermNetPayout,
    double longTermQuantity,
    double longTermAmount,
    double longTermCost,
    double longTermGain,
    double longTermExemptionApplied,
    double longTermTaxableGain,
    double longTermBaseTax,
    double longTermCess,
    double longTermTotalTax,
    double longTermNetPayout,
    double totalSellAmount,
    double totalCost,
    double totalGain,
    double totalTax,
    double netProceedsAfterTax,
    String projectedLtcgEligibleDate,
    long projectedLtcgDaysRemaining,
    double projectedLtcgTotalTax,
    double projectedLtcgNetPayout,
    double projectedLtcgTaxSavings,
    List<LotTaxBreakdown> lots,
    String taxRegimeLabel,
    String primaryTaxLabel,
    String longTermTaxLabel,
    String projectionLabel,
    boolean splitByHoldingPeriod,
    boolean longTermReliefAvailable,
    boolean taxApplies,
    double shortTermNetProfit,
    double longTermNetProfit,
    double netProfitAfterTax,
    double projectedLtcgNetProfit
) {
    public TaxEstimateResult {
        lots = lots != null ? List.copyOf(lots) : List.of();
        appliedRuleSummary = appliedRuleSummary != null ? appliedRuleSummary : "";
        domicileWarning = domicileWarning != null ? domicileWarning : "";
        projectedLtcgEligibleDate = projectedLtcgEligibleDate != null ? projectedLtcgEligibleDate : "";
        taxRegimeLabel = taxRegimeLabel != null ? taxRegimeLabel : "";
        primaryTaxLabel = primaryTaxLabel != null ? primaryTaxLabel : "";
        longTermTaxLabel = longTermTaxLabel != null ? longTermTaxLabel : "";
        projectionLabel = projectionLabel != null ? projectionLabel : "";
    }
}
