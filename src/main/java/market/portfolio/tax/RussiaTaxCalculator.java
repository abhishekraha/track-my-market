package market.portfolio.tax;

/**
 * Russia personal securities capital gains tax estimator (NDFL / Article 219.1):
 * - Domestic / EAEU exchange securities (.ME): <=36 months @ 13% NDFL; >36 months @ 0% long-term exemption
 * - Foreign exchange securities (e.g. US/India stocks): Art. 219.1 3-year 0% exemption does not apply -> 13% NDFL regardless of holding period
 */
public class RussiaTaxCalculator implements TaxCalculator {

    public static final String COUNTRY_CODE = "RU";
    public static final double NDFL_RATE = 0.13;
    public static final int LONG_TERM_MONTHS = 36;

    private static final String DOMESTIC_SUMMARY =
        "Russia Domestic Securities: <=36 mo (3 yrs) @ 13% NDFL; >36 mo eligible for 0% Art. 219.1 holding exemption.";
    private static final String FOREIGN_SUMMARY =
        "Foreign Asset (Russia Resident): Art. 219.1 3-year 0% exemption does not apply to non-Russian exchange shares; taxed @ 13% NDFL.";

    private static final TaxCountryInfo INFO = new TaxCountryInfo(
        COUNTRY_CODE,
        "Russia",
        true,
        "RUB",
        0.0,
        NDFL_RATE * 100.0,
        0.0,
        0.0,
        "Russia NDFL: Domestic shares >36 mo eligible for 0% Art. 219.1 exemption (<=36m @ 13%). Foreign exchange shares taxed @ 13% regardless of holding period."
    );

    private static final TaxCalculationSupport.CountryRuleConfig DOMESTIC_CONFIG =
        new TaxCalculationSupport.CountryRuleConfig(
            INFO, LONG_TERM_MONTHS, NDFL_RATE, 0.0, NDFL_RATE, 0.0, 0.0, true, true, false,
            true, true, true,
            "Russia Resident — NDFL (3-Year Exemption)",
            "NDFL (Held ≤ 36 Months)",
            "3-Year Holding Exemption (> 36 Months)",
            "If Held Past the 3-Year Threshold (0% NDFL)",
            DOMESTIC_SUMMARY, ""
        );

    private static final TaxCalculationSupport.CountryRuleConfig FOREIGN_CONFIG =
        new TaxCalculationSupport.CountryRuleConfig(
            INFO, LONG_TERM_MONTHS, NDFL_RATE, NDFL_RATE, NDFL_RATE, 0.0, 0.0, true, true, true,
            false, false, true,
            "Russia Resident — Foreign Securities (NDFL)",
            "NDFL (Foreign Securities)",
            "",
            "",
            FOREIGN_SUMMARY,
            "Art. 219.1 3-year 0% exemption applies to Russian/EAEU exchange securities; foreign exchange shares are taxed at 13% NDFL (15% above progressive threshold)."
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
