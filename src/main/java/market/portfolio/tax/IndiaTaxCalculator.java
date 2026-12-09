package market.portfolio.tax;

/**
 * India capital gains tax estimator (Finance Act 2024 rules):
 * - Domestic Indian listed equity (.NS / .BO / .IN):
 *   <= 12 months STCG @ 20% (Sec 111A); > 12 months LTCG @ 12.5% above Rs. 1,25,000 exemption (Sec 112A); +4% cess
 * - International / foreign shares (e.g. US stocks):
 *   <= 24 months STCG @ income tax slab rate (30% marginal estimate);
 *   > 24 months LTCG @ 12.5% without Sec 112A Rs. 1,25,000 exemption; +4% cess
 */
public class IndiaTaxCalculator implements TaxCalculator {

    public static final String COUNTRY_CODE = "IN";
    public static final double DOMESTIC_STCG_RATE = 0.20;
    public static final double FOREIGN_STCG_SLAB_RATE = 0.30;
    public static final double LTCG_RATE = 0.125;
    public static final double LTCG_ANNUAL_EXEMPTION = 125_000.0;
    public static final double CESS_RATE = 0.04;

    private static final String DOMESTIC_SUMMARY =
        "Domestic Indian Listed Equity: <=12 mo STCG @ 20% (Sec 111A); >12 mo LTCG @ 12.5% above ₹1,25,000 exemption (Sec 112A); STCL offsets LTCG; +4% cess.";
    private static final String FOREIGN_SUMMARY =
        "Foreign Asset (India Resident): <=24 mo STCG @ 30% income slab estimate; >24 mo LTCG @ 12.5% (no ₹1,25,000 Sec 112A exemption); STCL offsets LTCG; +4% cess.";

    private static final TaxCountryInfo INFO = new TaxCountryInfo(
        COUNTRY_CODE,
        "India",
        true,
        "INR",
        LTCG_ANNUAL_EXEMPTION,
        DOMESTIC_STCG_RATE * 100.0,
        LTCG_RATE * 100.0,
        CESS_RATE * 100.0,
        "Domestic listed equity: <=12m STCG @ 20%, >12m LTCG @ 12.5% (₹1.25L exempt). Foreign stocks: <=24m STCG @ 30% slab est., >24m LTCG @ 12.5% (no ₹1.25L exemption). +4% cess."
    );

    private static final String DOMESTIC_REGIME = "India Resident — Listed Equity (Dual-Term)";
    private static final String FOREIGN_REGIME = "India Resident — Foreign Equity (Dual-Term)";

    private static final TaxCalculationSupport.CountryRuleConfig DOMESTIC_CONFIG =
        new TaxCalculationSupport.CountryRuleConfig(
            INFO,
            12,
            DOMESTIC_STCG_RATE,
            LTCG_RATE,
            LTCG_RATE,
            LTCG_ANNUAL_EXEMPTION,
            CESS_RATE,
            true,
            false,
            false,
            true,
            true,
            true,
            DOMESTIC_REGIME,
            "Short-Term Capital Gains (STCG)",
            "Long-Term Capital Gains (LTCG)",
            "If Held Until Long-Term (LTCG)",
            DOMESTIC_SUMMARY,
            ""
        );

    private static final TaxCalculationSupport.CountryRuleConfig FOREIGN_CONFIG =
        new TaxCalculationSupport.CountryRuleConfig(
            INFO,
            24,
            FOREIGN_STCG_SLAB_RATE,
            LTCG_RATE,
            LTCG_RATE,
            0.0,
            CESS_RATE,
            true,
            false,
            true,
            true,
            true,
            true,
            FOREIGN_REGIME,
            "Foreign Asset — Short-Term (STCG)",
            "Foreign Asset — Long-Term (LTCG)",
            "If Held Until Foreign-Asset LTCG (24 Months)",
            FOREIGN_SUMMARY,
            "Treated as unlisted/foreign equity in India: 24-month LTCG threshold, 30% slab-rate STCG estimate, and no ₹1,25,000 Sec 112A exemption (verify DTAA/FX basis)."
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
