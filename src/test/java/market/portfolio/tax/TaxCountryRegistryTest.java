package market.portfolio.tax;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class TaxCountryRegistryTest {

    @Test
    @DisplayName("Should register India, US, Dubai/UAE, and Russia as supported tax calculators")
    void shouldListRegisteredCountriesAndResolveCalculators() {
        TaxCountryRegistry registry = new TaxCountryRegistry();

        assertThat(registry.listCountries())
            .extracting(TaxCountryInfo::countryCode)
            .containsExactly("IN", "US", "AE", "RU");

        assertThat(registry.listCountries()).allMatch(TaxCountryInfo::supported);

        assertThat(registry.requireCalculator("in")).isInstanceOf(IndiaTaxCalculator.class);
        assertThat(registry.requireCalculator("US")).isInstanceOf(UsTaxCalculator.class);
        assertThat(registry.requireCalculator("ae")).isInstanceOf(UaeTaxCalculator.class);
        assertThat(registry.requireCalculator("ru")).isInstanceOf(RussiaTaxCalculator.class);

        assertThatThrownBy(() -> registry.requireCalculator("ZZ"))
            .isInstanceOf(IllegalArgumentException.class);

        assertThat(TaxCountryRegistry.inferExchangeCountry("RELIANCE.BO")).isEqualTo("IN");
        assertThat(TaxCountryRegistry.inferExchangeCountry("BP.L")).isEqualTo("GB");
        assertThat(TaxCountryRegistry.inferExchangeCountry("SAP.DE")).isEqualTo("DE");
        assertThat(TaxCountryRegistry.inferExchangeCountry("BRK.B")).isEqualTo("US");
        assertThat(TaxCountryRegistry.inferExchangeCountry("SBER.ME")).isEqualTo("RU");
        assertThat(TaxCountryRegistry.inferExchangeCountry("EMAAR.DU")).isEqualTo("AE");
        assertThat(TaxCountryRegistry.inferExchangeCountry("BTC-USD")).isEmpty();
    }
}
