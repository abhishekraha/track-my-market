package market.portfolio.tax;

import market.portfolio.HoldingLot;
import market.portfolio.PortfolioRepository;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Path;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class TaxControllerTest {

    @TempDir
    Path tempDir;
    private PortfolioRepository repository;
    private TaxController controller;

    @BeforeEach
    void setUp() {
        repository = new PortfolioRepository(tempDir.resolve("portfolio.json"));
        controller = new TaxController(repository);
    }

    @AfterEach
    void tearDown() {
        repository.close();
    }

    @Test
    @DisplayName("Should return registered countries including India (supported) and US (placeholder)")
    void shouldListCountries() {
        String json = controller.handleGetCountriesJson();
        assertThat(json)
            .contains("\"countryCode\":\"IN\"", "\"supported\":true", "\"defaultCurrency\":\"INR\"")
            .contains("\"countryCode\":\"US\"", "\"supported\":true", "\"defaultCurrency\":\"USD\"")
            .contains("\"countryCode\":\"AE\"", "\"supported\":true", "\"defaultCurrency\":\"AED\"")
            .contains("\"countryCode\":\"RU\"", "\"supported\":true", "\"defaultCurrency\":\"RUB\"");
    }

    @Test
    @DisplayName("Should estimate STCG and LTCG across stock lots and support single-lot targeting")
    void shouldEstimateTaxForStockAndSingleLot() {
        repository.addLot(new HoldingLot("lt-1", "RELIANCE.NS", 10.0, 1000.0, "2024-06-01", "", 100L, 100L));
        repository.addLot(new HoldingLot("st-1", "RELIANCE.NS", 5.0, 1200.0, "2026-06-01", "", 200L, 200L));

        String allResp = controller.handleEstimateTaxJson("""
            {"countryCode":"IN","symbol":"RELIANCE.NS","sellPrice":1500.0,"sellDate":"2026-12-09","applyExemption":true,"includeCess":false}
            """);
        assertThat(allResp)
            .contains("\"success\":true")
            .contains("\"shortTermQuantity\":5.0")
            .contains("\"shortTermAmount\":7500.0")
            .contains("\"shortTermGain\":1500.0")
            .contains("\"shortTermTotalTax\":300.0")
            .contains("\"longTermQuantity\":10.0")
            .contains("\"longTermAmount\":15000.0")
            .contains("\"longTermGain\":5000.0")
            .contains("\"longTermTotalTax\":0.0")
            .contains("\"totalTax\":300.0")
            .contains("\"netProfitAfterTax\":6200.0")
            .contains("\"splitByHoldingPeriod\":true")
            .contains("\"taxApplies\":true")
            .contains("\"taxRegimeLabel\":\"India Resident")
            .contains("\"primaryTaxLabel\":\"Short-Term Capital Gains (STCG)\"")
            .contains("\"longTermTaxLabel\":\"Long-Term Capital Gains (LTCG)\"");

        String lotResp = controller.handleEstimateTaxJson("""
            {"countryCode":"IN","symbol":"RELIANCE.NS","lotId":"lt-1","sellPrice":1500.0,"sellDate":"2026-12-09"}
            """);
        assertThat(lotResp)
            .contains("\"shortTermQuantity\":0.0")
            .contains("\"longTermQuantity\":10.0");
    }

    @Test
    @DisplayName("Should reject unsupported domicile country, missing lots, and invalid numbers")
    void shouldValidateTaxEstimateRequests() {
        repository.addLot(new HoldingLot("l1", "TCS.NS", 2.0, 3500.0, "2026-01-01", "", 100L, 100L));

        assertThatThrownBy(() -> controller.handleEstimateTaxJson("""
            {"countryCode":"ZZ","symbol":"TCS.NS","sellPrice":3800.0}
            """)).isInstanceOf(IllegalArgumentException.class).hasMessageContaining("Unsupported");

        assertThatThrownBy(() -> controller.handleEstimateTaxJson("""
            {"countryCode":"IN","symbol":"INFY.NS","sellPrice":1500.0}
            """)).isInstanceOf(IllegalArgumentException.class).hasMessageContaining("No holding lots");

        assertThatThrownBy(() -> controller.handleEstimateTaxJson("""
            {"countryCode":"IN","symbol":"TCS.NS","sellPrice":0}
            """)).isInstanceOf(IllegalArgumentException.class);

        assertThatThrownBy(() -> controller.handleEstimateTaxJson("""
            {"countryCode":"IN","lotId":"l1","symbol":"INFY.NS","sellPrice":3800.0}
            """)).isInstanceOf(IllegalArgumentException.class).hasMessageContaining("mismatch");

        assertThatThrownBy(() -> controller.handleEstimateTaxJson("""
            {"countryCode":"IN","symbol":"TCS.NS","sellPrice":3800.0,"applyExemption":"yes"}
            """)).isInstanceOf(IllegalArgumentException.class).hasMessageContaining("boolean");

        assertThatThrownBy(() -> controller.handleEstimateTaxJson("""
            {"countryCode":"IN","symbol":"TCS.NS","sellPrice":3800.0,"includeCess":0}
            """)).isInstanceOf(IllegalArgumentException.class).hasMessageContaining("boolean");
    }
}
