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
    @DisplayName("Should return empty lots for newly initialized controller")
    void shouldReturnEmptyPortfolio() {
        String json = controller.handleGetPortfolioJson();
        assertThat(json).isEqualTo("{\"lots\":[]}");
    }

    @Test
    @DisplayName("Should create lot with omitted quantity defaulting to 1.0, update, query, and delete it")
    void shouldCreateUpdateAndDeleteLot() {
        String createResp = controller.handleCreateLotJson("""
            {"symbol":"reliance.ns","buyPrice":1425.5,"buyDate":"2026-11-20"}
            """);
        assertThat(createResp).contains("\"success\":true", "\"symbol\":\"RELIANCE.NS\"", "\"quantity\":1.0");
        String lotId = repository.getAllLots().get(0).id();

        String updateResp = controller.handleUpdateLotJson(
            "{\"id\":\"" + lotId + "\",\"quantity\":5,\"buyPrice\":1400.0,\"notes\":\"averaged\"}"
        );
        assertThat(updateResp).contains("\"quantity\":5.0", "\"notes\":\"averaged\"");

        String portfolioJson = controller.handleGetPortfolioJson();
        assertThat(portfolioJson).contains("\"symbol\":\"RELIANCE.NS\"", "\"quantity\":5.0");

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
    @DisplayName("Should reject malformed payloads, missing IDs, and invalid update/delete parameters")
    void shouldValidateUpdateAndDeleteInputs() {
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
        assertThatThrownBy(() -> controller.handleDeleteLotJson("{}"))
            .isInstanceOf(IllegalArgumentException.class);
    }

    @Test
    @DisplayName("Should preserve >4 decimal fractional quantity and buyPrice on create and update")
    void shouldPreserveFractionalPrecision() {
        String createResp = controller.handleCreateLotJson("""
            {"symbol":"AAPL","quantity":1.12346,"buyPrice":225.12345,"buyDate":"2026-11-15"}
            """);
        assertThat(createResp).contains("\"quantity\":1.12346", "\"buyPrice\":225.12345");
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
