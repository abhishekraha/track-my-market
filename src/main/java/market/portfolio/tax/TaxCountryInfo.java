package market.portfolio.tax;

/**
 * Metadata descriptor for a tax domicile module displayed in the UI country selector.
 */
public record TaxCountryInfo(
    String countryCode,
    String countryName,
    boolean supported,
    String defaultCurrency,
    double annualLtcgExemption,
    double shortTermRatePct,
    double longTermRatePct,
    double cessRatePct,
    String rulesSummary
) {
}
