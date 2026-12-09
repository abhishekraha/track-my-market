package market.portfolio.tax;

/**
 * Dubai / United Arab Emirates (UAE) individual equity capital gains estimator:
 * - 0% personal capital gains tax on both domestic and international individual stock sales.
 */
public class UaeTaxCalculator implements TaxCalculator {

    public static final String COUNTRY_CODE = "AE";

    private static final String DOMESTIC_SUMMARY =
        "Dubai / UAE Domestic Equity: 0% personal capital gains tax on STCG and LTCG.";
    private static final String FOREIGN_SUMMARY =
        "International Asset (Dubai / UAE Domicile): 0% UAE personal capital gains tax on worldwide equities.";

    private static final TaxCountryInfo INFO = new TaxCountryInfo(
        COUNTRY_CODE,
        "Dubai / UAE",
        true,
        "AED",
        0.0,
        0.0,
        0.0,
        0.0,
        "Dubai / UAE: 0% personal capital gains tax on both domestic and international individual equity sales."
    );

    private static final TaxCalculationSupport.CountryRuleConfig DOMESTIC_CONFIG =
        new TaxCalculationSupport.CountryRuleConfig(
            INFO, 12, 0.0, 0.0, 0.0, 0.0, 0.0, true, true, false,
            false, false, false,
            "UAE Resident — 0% Personal Capital Gains",
            "Capital Gains Tax",
            "",
            "",
            DOMESTIC_SUMMARY, ""
        );

    private static final TaxCalculationSupport.CountryRuleConfig FOREIGN_CONFIG =
        new TaxCalculationSupport.CountryRuleConfig(
            INFO, 12, 0.0, 0.0, 0.0, 0.0, 0.0, true, true, true,
            false, false, false,
            "UAE Resident — 0% Personal Capital Gains",
            "Capital Gains Tax",
            "",
            "",
            FOREIGN_SUMMARY,
            "UAE levies 0% personal capital gains tax on worldwide stocks; check if the foreign exchange charges non-resident withholding/STT."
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
