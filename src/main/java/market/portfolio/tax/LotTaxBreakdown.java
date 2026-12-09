package market.portfolio.tax;

/**
 * Per-lot classification and capital gains tax breakdown for a simulated sell.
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
    double estimatedTax
) {
}
