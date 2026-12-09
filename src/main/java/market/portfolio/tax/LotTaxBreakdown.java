package market.portfolio.tax;

/**
 * Per-lot classification, capital gains tax breakdown, and LTCG eligibility timeline.
 */
public record LotTaxBreakdown(
    String lotId,
    String buyDate,
    double quantity,
    double buyPrice,
    double sellPrice,
    double sellAmount,
    double costBasis,
    double gain,
    long holdingDays,
    String term,
    long daysUntilLtcg,
    String ltcgEligibleDate,
    double estimatedTax
) {
    public LotTaxBreakdown {
        ltcgEligibleDate = ltcgEligibleDate != null ? ltcgEligibleDate : "";
    }
}
