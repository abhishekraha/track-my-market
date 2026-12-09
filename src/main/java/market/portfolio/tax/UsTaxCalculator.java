package market.portfolio.tax;

/**
 * United States federal equity capital gains tax estimator:
 * - Worldwide taxation applies (>12 months LTCG @ 15%, <=12 months STCG @ 24% ordinary bracket est.)
 * - Losses net across STCG and LTCG buckets
 */
public class UsTaxCalculator implements TaxCalculator {

    public static final String COUNTRY_CODE = "US";
    public static final double STCG_RATE = 0.24;
    public static final double LTCG_RATE = 0.15;

    private static final String DOMESTIC_SUMMARY =
        "US Domestic Equity: <=12 mo STCG @ 24% ordinary bracket est.; >12 mo LTCG @ 15% federal tier (state/NIIT excluded).";
    private static final String FOREIGN_SUMMARY =
        "Foreign Asset (US Tax Resident): Worldwide federal rules apply (<=12 mo STCG @ 24% est.; >12 mo LTCG @ 15%). Verify Form 1116 foreign tax credit.";

    private static final TaxCountryInfo INFO = new TaxCountryInfo(
        COUNTRY_CODE,
        "United States",
        true,
        "USD",
        0.0,
        STCG_RATE * 100.0,
        LTCG_RATE * 100.0,
        0.0,
        "US Federal (standard bracket estimate): <=12 months STCG @ 24% ordinary bracket; >12 months LTCG @ 15% (worldwide gains taxed; state/NIIT excluded)."
    );

    private static final TaxCalculationSupport.CountryRuleConfig DOMESTIC_CONFIG =
        new TaxCalculationSupport.CountryRuleConfig(
            INFO, 12, STCG_RATE, LTCG_RATE, LTCG_RATE, 0.0, 0.0, true, true, false,
            true, true, true,
            "US Resident — Federal (Dual-Term)",
            "Short-Term (Ordinary Income)",
            "Long-Term (Preferential)",
            "If Held Until Long-Term (LTCG)",
            DOMESTIC_SUMMARY, ""
        );

    private static final TaxCalculationSupport.CountryRuleConfig FOREIGN_CONFIG =
        new TaxCalculationSupport.CountryRuleConfig(
            INFO, 12, STCG_RATE, LTCG_RATE, LTCG_RATE, 0.0, 0.0, true, true, true,
            true, true, true,
            "US Resident — Worldwide Federal",
            "Short-Term (Ordinary Income)",
            "Long-Term (Preferential)",
            "If Held Until Long-Term (LTCG)",
            FOREIGN_SUMMARY,
            "US federal worldwide capital gains tax applies (12-month LTCG threshold); verify foreign withholding credit (Form 1116) and USD FX cost basis."
        );

    @Override
    public TaxCountryInfo countryInfo() {
        return INFO;
    }

    @Override
    public TaxEstimateResult estimate(TaxEstimateRequest request) {
        return TaxCalculationSupport.calculate(request, DOMESTIC_CONFIG, FOREIGN_CONFIG);
    }
}
