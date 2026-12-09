package market.portfolio;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import java.util.List;
import static org.assertj.core.api.Assertions.assertThat;

class PortfolioJsonCodecTest {
    @Test
    @DisplayName("Should roundtrip serialize and deserialize lots and realized trades")
    void shouldRoundtripSnapshot() {
        HoldingLot lot = new HoldingLot("lot-1", "RELIANCE.NS", 10.5, 1350.25, "2026-10-01", "Long \"core\" hold", 1000L, 2000L);
        RealizedTrade trade = new RealizedTrade("tr-1", "lot-0", "TCS.NS", 5.0, 3800.0, "2026-09-10", 4000.0, "2026-11-01", 1000.0, 5.2632, 3000L);

        String json = PortfolioJsonCodec.serialize(List.of(lot), List.of(trade));
        PortfolioJsonCodec.Snapshot snap = PortfolioJsonCodec.deserialize(json);

        assertThat(snap.lots()).containsExactly(lot);
        assertThat(snap.realizedTrades()).containsExactly(trade);
    }

    @Test
    @DisplayName("Should recover cleanly from corrupt JSON and skip malformed records")
    void shouldRecoverFromCorruptAndPartialJson() {
        assertThat(PortfolioJsonCodec.deserialize("not-json{")).isEqualTo(new PortfolioJsonCodec.Snapshot(List.of(), List.of()));
        String mixed = """
            {
              "lots": [
                {"id": "ok-1", "symbol": "INFY.NS", "quantity": 2, "buyPrice": 1500.0, "buyDate": "2026-11-01"},
                {"id": "", "symbol": "BAD"},
                {"symbol": "NO_ID", "buyPrice": -5}
              ],
              "realizedTrades": [
                {"id": "rt-1", "lotId": "ok-0", "symbol": "ITC.NS", "quantity": 4, "buyPrice": 400.0, "buyDate": "2026-01-01", "sellPrice": 450.0, "sellDate": "2026-02-01", "realizedPnl": 200.0, "realizedPnlPct": 12.5, "closedAtEpochMs": 999},
                {"id": "bad-rt", "quantity": 0}
              ]
            }
            """;
        PortfolioJsonCodec.Snapshot snap = PortfolioJsonCodec.deserialize(mixed);
        assertThat(snap.lots()).hasSize(1);
        assertThat(snap.lots().get(0).id()).isEqualTo("ok-1");
        assertThat(snap.realizedTrades()).hasSize(1);
        assertThat(snap.realizedTrades().get(0).id()).isEqualTo("rt-1");
    }

    @Test
    @DisplayName("Should serialize API portfolio response with lots and realizedTrades arrays")
    void shouldSerializeApiResponse() {
        String empty = PortfolioJsonCodec.serializePortfolioResponse(List.of(), List.of());
        assertThat(empty).isEqualTo("{\"lots\":[],\"realizedTrades\":[]}");

        HoldingLot lot = new HoldingLot("lot-1", "TCS.NS", 1.0, 500.0, "2026-10-01", null, 100L, 200L);
        assertThat(lot.notes()).isEqualTo("");
        RealizedTrade trade = new RealizedTrade("tr-1", "lot-0", "INFY.NS", 2.0, 1000.0, "2026-09-01", 1100.0, "2026-10-01", 200.0, 10.0, 300L);

        String lotJson = PortfolioJsonCodec.serializeLot(lot);
        assertThat(lotJson).contains("\"quantity\":1.0000").contains("\"buyPrice\":500.0000").contains("\"notes\":\"\"");

        String tradeJson = PortfolioJsonCodec.serializeRealizedTrade(trade);
        assertThat(tradeJson)
            .contains("\"quantity\":2.0000")
            .contains("\"buyPrice\":1000.0000")
            .contains("\"sellPrice\":1100.0000")
            .contains("\"realizedPnl\":200.0000")
            .contains("\"realizedPnlPct\":10.0000");

        String response = PortfolioJsonCodec.serializePortfolioResponse(List.of(lot), List.of(trade));
        assertThat(response).isEqualTo("{\"lots\":[" + lotJson + "],\"realizedTrades\":[" + tradeJson + "]}");
    }
}
