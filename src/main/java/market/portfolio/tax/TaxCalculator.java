package market.portfolio.tax;

/**
 * Pluggable per-country capital gains tax calculator contract.
 * Implement one class per tax domicile and register it in {@link TaxCountryRegistry}.
 */
public interface TaxCalculator {

    /**
     * Returns country metadata and rule summary for UI selection and API discovery.
     */
    TaxCountryInfo countryInfo();

    /**
     * Simulates short-term and long-term capital gains tax for the given sell request.
     */
    TaxEstimateResult estimate(TaxEstimateRequest request);
}
