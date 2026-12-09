package market.portfolio;

import market.provider.MarketDataProvider;
import market.provider.RawMarketQuote;
import market.provider.yahoo.YahooFinanceProvider;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.function.Consumer;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class PortfolioRepositoryTest {
    @TempDir
    Path tempDir;

    @Test
    @DisplayName("Should persist lots, reload from disk, and auto-subscribe held symbols")
    void shouldPersistReloadAndAutoSubscribe() throws Exception {
        Path file = tempDir.resolve("portfolio.json");
        YahooFinanceProvider provider1 = new YahooFinanceProvider();
        try (PortfolioRepository repo1 = new PortfolioRepository(file, provider1)) {
            repo1.addLot(new HoldingLot("l1", "RELIANCE.NS", 5.0, 1400.0, "2026-10-15", "core", 100L, 100L));
            assertThat(provider1.getSubscribedSymbols()).contains("RELIANCE.NS");
        }
        YahooFinanceProvider provider2 = new YahooFinanceProvider();
        try (PortfolioRepository repo2 = new PortfolioRepository(file, provider2)) {
            assertThat(repo2.getAllLots()).hasSize(1);
            assertThat(repo2.getLot("l1").buyPrice()).isEqualTo(1400.0);
            assertThat(provider2.getSubscribedSymbols()).contains("RELIANCE.NS");
        }
    }

    @Test
    @DisplayName("Should recover cleanly when storage file contains invalid JSON")
    void shouldRecoverFromCorruptFile() throws Exception {
        Path file = tempDir.resolve("portfolio.json");
        Files.writeString(file, "{corrupt");
        try (PortfolioRepository repo = new PortfolioRepository(file)) {
            assertThat(repo.getAllLots()).isEmpty();
        }
    }

    @Test
    @DisplayName("Should support updateLot, deleteLot, and sorted getAllLots with tie-break")
    void shouldSupportCrudAndSorting() {
        Path file = tempDir.resolve("portfolio-crud.json");
        try (PortfolioRepository repo = new PortfolioRepository(file)) {
            HoldingLot lotA = new HoldingLot("lot-a", "INFY.NS", 10.0, 1500.0, "2026-10-01", "first", 100L, 100L);
            HoldingLot lotB = new HoldingLot("lot-b", "TCS.NS", 5.0, 3500.0, "2026-10-02", "second", 200L, 200L);
            HoldingLot lotC = new HoldingLot("lot-c", "AAPL", 2.0, 220.0, "2026-10-02", "tie", 200L, 200L);

            repo.addLot(lotA);
            repo.addLot(lotB);
            repo.addLot(lotC);

            assertThat(repo.getAllLots()).containsExactly(lotB, lotC, lotA);

            HoldingLot updatedA = new HoldingLot("lot-a", "INFY.NS", 12.0, 1520.0, "2026-10-01", "edited", 100L, 300L);
            repo.updateLot(updatedA);
            assertThat(repo.getLot("lot-a")).isEqualTo(updatedA);

            assertThat(repo.deleteLot("lot-b")).isTrue();
            assertThat(repo.deleteLot("lot-b")).isFalse();
            assertThat(repo.getAllLots()).containsExactly(lotC, updatedA);
        }
    }

    @Test
    @DisplayName("Should avoid duplicate subscriptions when symbol is already subscribed")
    void shouldAvoidDuplicateSubscriptions() {
        Path file = tempDir.resolve("portfolio-sub.json");
        List<String> subscribeCalls = new ArrayList<>();
        List<String> subscribed = new ArrayList<>();

        MarketDataProvider provider = new MarketDataProvider() {
            @Override
            public void start() {}

            @Override
            public void stop() {}

            @Override
            public void subscribe(List<String> symbols) {
                subscribeCalls.addAll(symbols);
                subscribed.addAll(symbols);
            }

            @Override
            public List<String> getSubscribedSymbols() {
                return Collections.unmodifiableList(subscribed);
            }

            @Override
            public void registerTickListener(Consumer<RawMarketQuote> listener) {}
        };

        try (PortfolioRepository repo = new PortfolioRepository(file, provider)) {
            repo.addLot(new HoldingLot("l1", "SBIN.NS", 10.0, 800.0, "2026-10-01", "", 100L, 100L));
            repo.addLot(new HoldingLot("l2", "SBIN.NS", 5.0, 810.0, "2026-10-02", "", 200L, 200L));
            assertThat(subscribeCalls).containsExactly("SBIN.NS");
        }
    }

    @Test
    @DisplayName("Should reject updateLot for deleted lots and never resurrect them")
    void shouldRejectUpdateForDeletedLot() {
        Path file = tempDir.resolve("portfolio-update-guard.json");
        try (PortfolioRepository repo = new PortfolioRepository(file)) {
            HoldingLot deletedLot = new HoldingLot("l-del", "AAPL", 2.0, 200.0, "2026-10-01", "", 100L, 100L);
            repo.addLot(deletedLot);
            assertThat(repo.deleteLot("l-del")).isTrue();

            HoldingLot resurrectAttempt = new HoldingLot("l-del", "AAPL", 5.0, 210.0, "2026-10-01", "resurrect", 100L, 200L);
            assertThatThrownBy(() -> repo.updateLot(resurrectAttempt))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("not found");
            assertThatThrownBy(() -> repo.updateLot("l-del", lot -> resurrectAttempt))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("not found");
            assertThat(repo.getLot("l-del")).isNull();
        }
    }
}
