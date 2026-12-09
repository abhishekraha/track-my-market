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
    @DisplayName("Should support partial sell, full sell, and reject oversell atomically")
    void shouldHandlePartialFullAndOversell() {
        Path file = tempDir.resolve("portfolio.json");
        try (PortfolioRepository repo = new PortfolioRepository(file)) {
            repo.addLot(new HoldingLot("l1", "TCS.NS", 10.0, 3500.0, "2026-09-01", "", 100L, 100L));

            PortfolioRepository.SellResult partial = repo.sellLot("l1", 4.0, 3750.0, "2026-11-01");
            assertThat(partial.trade().realizedPnl()).isEqualTo(1000.0);
            assertThat(partial.trade().realizedPnlPct()).isBetween(7.14, 7.15);
            assertThat(partial.remainingLot()).isNotNull();
            assertThat(partial.remainingLot().quantity()).isEqualTo(6.0);

            assertThatThrownBy(() -> repo.sellLot("l1", 6.5, 3800.0, "2026-11-02"))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("exceeds");
            assertThat(repo.getLot("l1").quantity()).isEqualTo(6.0);
            assertThat(repo.getRealizedTrades()).hasSize(1);

            PortfolioRepository.SellResult full = repo.sellLot("l1", 6.0, 3600.0, "2026-11-03");
            assertThat(full.remainingLot()).isNull();
            assertThat(repo.getLot("l1")).isNull();
            assertThat(repo.getRealizedTrades()).hasSize(2);
        }
    }

    @Test
    @DisplayName("Should recover cleanly when storage file contains invalid JSON")
    void shouldRecoverFromCorruptFile() throws Exception {
        Path file = tempDir.resolve("portfolio.json");
        Files.writeString(file, "{corrupt");
        try (PortfolioRepository repo = new PortfolioRepository(file)) {
            assertThat(repo.getAllLots()).isEmpty();
            assertThat(repo.getRealizedTrades()).isEmpty();
        }
    }

    @Test
    @DisplayName("Should support updateLot, deleteLot, deleteRealizedTrade, and sorted getAllLots with tie-break")
    void shouldSupportCrudSortingAndTradeDeletion() {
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

            PortfolioRepository.SellResult sell = repo.sellLot("lot-c", 2.0, 230.0, "2026-10-05");
            assertThat(repo.getRealizedTrades()).hasSize(1);
            assertThat(repo.deleteRealizedTrade(sell.trade().id())).isTrue();
            assertThat(repo.deleteRealizedTrade("non-existent")).isFalse();
            assertThat(repo.getRealizedTrades()).isEmpty();

            assertThat(repo.deleteLot("lot-b")).isTrue();
            assertThat(repo.deleteLot("lot-b")).isFalse();
            assertThat(repo.getAllLots()).containsExactly(updatedA);
        }
    }

    @Test
    @DisplayName("Should reject invalid sell parameters and cap realized trade history at MAX_REALIZED_HISTORY")
    void shouldValidateSellInputsAndCapHistory() {
        Path file = tempDir.resolve("portfolio-cap.json");
        try (PortfolioRepository repo = new PortfolioRepository(file)) {
            assertThatThrownBy(() -> repo.sellLot("missing", 1.0, 100.0, "2026-11-01"))
                .isInstanceOf(IllegalArgumentException.class);

            repo.addLot(new HoldingLot("l1", "AAPL", 1000.0, 100.0, "2026-10-01", "", 100L, 100L));

            assertThatThrownBy(() -> repo.sellLot("l1", 0.0, 105.0, "2026-11-01"))
                .isInstanceOf(IllegalArgumentException.class);
            assertThatThrownBy(() -> repo.sellLot("l1", 1.0, -5.0, "2026-11-01"))
                .isInstanceOf(IllegalArgumentException.class);

            for (int i = 0; i < PortfolioRepository.MAX_REALIZED_HISTORY + 15; i++) {
                repo.sellLot("l1", 1.0, 100.0 + i, "2026-11-01");
            }

            List<RealizedTrade> trades = repo.getRealizedTrades();
            assertThat(trades).hasSize(PortfolioRepository.MAX_REALIZED_HISTORY);
            assertThat(trades.getFirst().sellPrice()).isEqualTo(100.0 + PortfolioRepository.MAX_REALIZED_HISTORY + 14);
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
    @DisplayName("Should persist and reload RealizedTrade history across repository instances")
    void shouldPersistAndReloadRealizedTrades() {
        Path file = tempDir.resolve("portfolio-realized.json");
        RealizedTrade soldTrade;
        try (PortfolioRepository repo1 = new PortfolioRepository(file)) {
            repo1.addLot(new HoldingLot("l1", "TCS.NS", 3.0, 3500.0, "2026-09-01", "", 100L, 100L));
            soldTrade = repo1.sellLot("l1", 1.5, 3700.0, "2026-11-10").trade();
        }
        try (PortfolioRepository repo2 = new PortfolioRepository(file)) {
            assertThat(repo2.getAllLots()).hasSize(1);
            assertThat(repo2.getLot("l1").quantity()).isEqualTo(1.5);
            assertThat(repo2.getRealizedTrades()).containsExactly(soldTrade);
        }
    }

    @Test
    @DisplayName("Should create and full-sell a fractional lot with >4 decimal precision")
    void shouldCreateAndFullSellFractionalLot() {
        Path file = tempDir.resolve("portfolio-frac.json");
        try (PortfolioRepository repo = new PortfolioRepository(file)) {
            repo.addLot(new HoldingLot("frac-1", "BTC-USD", 1.12346, 50000.0, "2026-11-01", "", 100L, 100L));
            PortfolioRepository.SellResult full = repo.sellLot("frac-1", 1.12346, 55000.0, "2026-12-01");
            assertThat(full.remainingLot()).isNull();
            assertThat(full.trade().quantity()).isEqualTo(1.12346);
            assertThat(repo.getLot("frac-1")).isNull();
            assertThat(repo.getAllLots()).isEmpty();
        }
    }

    @Test
    @DisplayName("Should reject updateLot for deleted or fully sold lots and never resurrect them")
    void shouldRejectUpdateForDeletedOrSoldLot() {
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

            HoldingLot soldLot = new HoldingLot("l-sold", "MSFT", 4.0, 400.0, "2026-10-01", "", 100L, 100L);
            repo.addLot(soldLot);
            repo.sellLot("l-sold", 4.0, 420.0, "2026-11-01");

            assertThatThrownBy(() -> repo.updateLot("l-sold", lot -> new HoldingLot(
                lot.id(), lot.symbol(), 10.0, lot.buyPrice(), lot.buyDate(), "stale", lot.createdAtEpochMs(), 300L
            )))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("not found");
            assertThat(repo.getLot("l-sold")).isNull();
        }
    }
}
