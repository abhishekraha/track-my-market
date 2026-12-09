package market.portfolio;

import market.provider.yahoo.YahooFinanceProvider;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Path;
import java.time.LocalDate;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class PortfolioControllerTest {
    @TempDir
    Path tempDir;
    private PortfolioRepository repository;
    private PortfolioController controller;

    @BeforeEach
    void setUp() {
        repository = new PortfolioRepository(tempDir.resolve("portfolio.json"), new YahooFinanceProvider());
        controller = new PortfolioController(repository);
    }

    @AfterEach
    void tearDown() {
        repository.close();
    }

    @Test
    @DisplayName("Should return empty lots and realizedTrades for newly initialized controller")
    void shouldReturnEmptyPortfolio() {
        String json = controller.handleGetPortfolioJson();
        assertThat(json).isEqualTo("{\"lots\":[],\"realizedTrades\":[]}");
    }

    @Test
    @DisplayName("Should create lot with omitted quantity defaulting to 1.0 and update/sell/delete it")
    void shouldCreateUpdateSellAndDeleteLot() {
        String createResp = controller.handleCreateLotJson("""
            {"symbol":"reliance.ns","buyPrice":1425.5,"buyDate":"2026-11-20"}
            """);
        assertThat(createResp).contains("\"success\":true", "\"symbol\":\"RELIANCE.NS\"", "\"quantity\":1.0");
        String lotId = repository.getAllLots().get(0).id();

        String updateResp = controller.handleUpdateLotJson(
            "{\"id\":\"" + lotId + "\",\"quantity\":5,\"buyPrice\":1400.0,\"notes\":\"averaged\"}"
        );
        assertThat(updateResp).contains("\"quantity\":5.0", "\"notes\":\"averaged\"");

        // Omitted quantity on sell defaults to selling full remaining lot
        String sellResp = controller.handleSellLotJson(
            "{\"id\":\"" + lotId + "\",\"sellPrice\":1500.0,\"sellDate\":\"2026-12-01\"}"
        );
        assertThat(sellResp).contains("\"success\":true", "\"realizedPnl\":500.0", "\"remainingLot\":null");
        assertThat(repository.getAllLots()).isEmpty();

        String tradeId = repository.getRealizedTrades().get(0).id();
        String delTradeResp = controller.handleDeleteRealizedJson("{\"id\":\"" + tradeId + "\"}");
        assertThat(delTradeResp).contains("\"success\":true", tradeId);
        assertThat(repository.getRealizedTrades()).isEmpty();
    }

    @Test
    @DisplayName("Should support partial sell, getPortfolio snapshot, and lot deletion")
    void shouldSupportPartialSellAndDeleteLot() {
        controller.handleCreateLotJson("""
            {"symbol":"TCS.NS","quantity":10,"buyPrice":3800.0,"buyDate":"2026-10-15","notes":"initial"}
            """);
        String lotId = repository.getAllLots().get(0).id();

        String partialSellResp = controller.handleSellLotJson(
            "{\"id\":\"" + lotId + "\",\"quantity\":4,\"sellPrice\":4000.0}"
        );
        assertThat(partialSellResp)
            .contains("\"success\":true", "\"realizedPnl\":800.0", "\"remainingLot\":{\"id\":\"" + lotId + "\"")
            .contains("\"quantity\":6.0", "\"sellDate\":\"" + LocalDate.now() + "\"");

        String portfolioJson = controller.handleGetPortfolioJson();
        assertThat(portfolioJson).contains("\"symbol\":\"TCS.NS\"", "\"realizedTrades\":[{");

        String deleteLotResp = controller.handleDeleteLotJson("{\"id\":\"" + lotId + "\"}");
        assertThat(deleteLotResp).isEqualTo("{\"success\":true,\"deletedId\":\"" + lotId + "\"}");
        assertThat(repository.getAllLots()).isEmpty();

        String deleteMissingResp = controller.handleDeleteLotJson("{\"id\":\"missing-id\"}");
        assertThat(deleteMissingResp).isEqualTo("{\"success\":false,\"deletedId\":\"missing-id\"}");
    }

    @Test
    @DisplayName("Should reject invalid symbol, non-positive buyPrice, invalid quantity, and bad buyDate")
    void shouldValidateInputsStrictly() {
        assertThatThrownBy(() -> controller.handleCreateLotJson("{\"symbol\":\"BAD SYMBOL!\",\"buyPrice\":100}"))
            .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> controller.handleCreateLotJson("{\"symbol\":\"AAPL\",\"buyPrice\":0}"))
            .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> controller.handleCreateLotJson("{\"symbol\":\"AAPL\",\"buyPrice\":100,\"quantity\":-2}"))
            .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> controller.handleCreateLotJson("{\"symbol\":\"AAPL\",\"buyPrice\":100,\"quantity\":\"abc\"}"))
            .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> controller.handleCreateLotJson("{\"symbol\":\"AAPL\",\"buyPrice\":100,\"buyDate\":\"20-11-2026\"}"))
            .isInstanceOf(IllegalArgumentException.class);
        // Omitted buyDate defaults cleanly to today
        String ok = controller.handleCreateLotJson("{\"symbol\":\"AAPL\",\"buyPrice\":220.0}");
        assertThat(ok).contains("\"buyDate\":\"" + LocalDate.now() + "\"");
    }

    @Test
    @DisplayName("Should reject malformed payloads, missing IDs, and invalid update/sell parameters")
    void shouldValidateUpdateSellAndDeleteInputs() {
        assertThatThrownBy(() -> controller.handleCreateLotJson(null))
            .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> controller.handleCreateLotJson("[]"))
            .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> controller.handleCreateLotJson("{\"symbol\":\"AAPL\",\"buyPrice\":\"not-a-number\"}"))
            .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> controller.handleCreateLotJson("{\"symbol\":\"AAPL\",\"buyPrice\":100,\"quantity\":0}"))
            .isInstanceOf(IllegalArgumentException.class);

        controller.handleCreateLotJson("{\"symbol\":\"INFY.NS\",\"quantity\":3,\"buyPrice\":1500.0}");
        String lotId = repository.getAllLots().get(0).id();

        assertThatThrownBy(() -> controller.handleUpdateLotJson("{\"id\":\"unknown\",\"buyPrice\":1600}"))
            .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> controller.handleUpdateLotJson("{\"id\":\"" + lotId + "\",\"quantity\":\"bad\"}"))
            .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> controller.handleUpdateLotJson("{\"id\":\"" + lotId + "\",\"buyDate\":\"invalid\"}"))
            .isInstanceOf(IllegalArgumentException.class);

        assertThatThrownBy(() -> controller.handleSellLotJson("{\"id\":\"" + lotId + "\",\"sellPrice\":0}"))
            .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> controller.handleSellLotJson("{\"id\":\"" + lotId + "\",\"sellPrice\":1600,\"quantity\":10}"))
            .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> controller.handleSellLotJson("{\"id\":\"" + lotId + "\",\"sellPrice\":1600,\"sellDate\":\"2026/12/01\"}"))
            .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> controller.handleDeleteLotJson("{}"))
            .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> controller.handleDeleteRealizedJson("   "))
            .isInstanceOf(IllegalArgumentException.class);
    }

    @Test
    @DisplayName("Should create and full-sell a 1.12346 fractional lot without precision rounding error")
    void shouldCreateAndFullSellFractionalLot() {
        String createResp = controller.handleCreateLotJson("""
            {"symbol":"AAPL","quantity":1.12346,"buyPrice":225.12345,"buyDate":"2026-11-15"}
            """);
        assertThat(createResp).contains("\"quantity\":1.12346", "\"buyPrice\":225.12345");
        String lotId = repository.getAllLots().get(0).id();

        String sellResp = controller.handleSellLotJson(
            "{\"id\":\"" + lotId + "\",\"quantity\":1.12346,\"sellPrice\":235.12345,\"sellDate\":\"2026-12-01\"}"
        );
        assertThat(sellResp).contains("\"success\":true", "\"quantity\":1.12346", "\"remainingLot\":null");
        assertThat(repository.getAllLots()).isEmpty();
    }

    @Test
    @DisplayName("Should clear notes to empty string on update and reject non-string id, symbol, or notes")
    void shouldClearNotesOnUpdateAndRejectNonStringFields() {
        controller.handleCreateLotJson("""
            {"symbol":"TCS.NS","quantity":2,"buyPrice":3500.0,"notes":"initial note"}
            """);
        String lotId = repository.getAllLots().get(0).id();

        String clearedResp = controller.handleUpdateLotJson(
            "{\"id\":\"" + lotId + "\",\"notes\":\"\"}"
        );
        assertThat(clearedResp).contains("\"notes\":\"\"");
        assertThat(repository.getLot(lotId).notes()).isEqualTo("");

        assertThatThrownBy(() -> controller.handleCreateLotJson("{\"symbol\":123,\"buyPrice\":100}"))
            .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> controller.handleCreateLotJson("{\"symbol\":\"AAPL\",\"buyPrice\":100,\"notes\":999}"))
            .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> controller.handleUpdateLotJson("{\"id\":123,\"buyPrice\":100}"))
            .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> controller.handleUpdateLotJson("{\"id\":\"" + lotId + "\",\"symbol\":[\"TCS.NS\"]}"))
            .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> controller.handleUpdateLotJson("{\"id\":\"" + lotId + "\",\"notes\":42}"))
            .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> controller.handleDeleteLotJson("{\"id\":123}"))
            .isInstanceOf(IllegalArgumentException.class);
    }
}
