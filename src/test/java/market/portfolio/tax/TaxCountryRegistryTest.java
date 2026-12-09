package market.portfolio.tax;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class TaxCountryRegistryTest {

    @Test
    @DisplayName("Should expose India as supported and US as extensible placeholder in country registry")
    void shouldListRegisteredCountriesAndResolveCalculators() {
        TaxCountryRegistry registry = new TaxCountryRegistry();

        assertThat(registry.listCountries())
            .extracting(TaxCountryInfo::countryCode)
            .containsExactly("IN", "US");

        TaxCountryInfo india = registry.listCountries().get(0);
        assertThat(india.supported()).isTrue();
        assertThat(india.defaultCurrency()).isEqualTo("INR");

        TaxCountryInfo us = registry.listCountries().get(1);
        assertThat(us.supported()).isFalse();
        assertThat(us.defaultCurrency()).isEqualTo("USD");

        assertThat(registry.requireCalculator("in")).isInstanceOf(IndiaTaxCalculator.class);
        assertThatThrownBy(() -> registry.requireCalculator("US"))
            .isInstanceOf(IllegalArgumentException.class)
            .hasMessageContaining("not yet implemented");
        assertThatThrownBy(() -> registry.requireCalculator("ZZ"))
            .isInstanceOf(IllegalArgumentException.class);

        assertThat(TaxCountryRegistry.inferExchangeCountry("RELIANCE.BO")).isEqualTo("IN");
        assertThat(TaxCountryRegistry.inferExchangeCountry("BP.L")).isEqualTo("GB");
        assertThat(TaxCountryRegistry.inferExchangeCountry("SAP.DE")).isEqualTo("DE");
        assertThat(TaxCountryRegistry.inferExchangeCountry("BRK.B")).isEqualTo("US");
        assertThat(TaxCountryRegistry.inferExchangeCountry("BTC-USD")).isEmpty();
    }
}
