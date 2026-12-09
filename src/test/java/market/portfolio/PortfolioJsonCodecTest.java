package market.portfolio;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import java.util.List;
import static org.assertj.core.api.Assertions.assertThat;

class PortfolioJsonCodecTest {
    @Test
    @DisplayName("Should roundtrip serialize and deserialize holding lots")
    void shouldRoundtripLots() {
        HoldingLot lot = new HoldingLot("lot-1", "RELIANCE.NS", 10.5, 1350.25, "2026-10-01", "Long \"core\" hold", 1000L, 2000L);

        String json = PortfolioJsonCodec.serialize(List.of(lot));
        List<HoldingLot> loaded = PortfolioJsonCodec.deserialize(json);

        assertThat(loaded).containsExactly(lot);
    }

    @Test
    @DisplayName("Should recover cleanly from corrupt JSON, ignore legacy fields, and skip malformed lots")
    void shouldRecoverFromCorruptAndPartialJson() {
        assertThat(PortfolioJsonCodec.deserialize("not-json{")).isEmpty();
        String mixed = """
            {
              "lots": [
                {"id": "ok-1", "symbol": "INFY.NS", "quantity": 2, "buyPrice": 1500.0, "buyDate": "2026-11-01"},
                {"id": "", "symbol": "BAD"},
                {"symbol": "NO_ID", "buyPrice": -5}
              ],
              "realizedTrades": [
                {"id": "legacy-1", "symbol": "ITC.NS"}
              ]
            }
            """;
        List<HoldingLot> loaded = PortfolioJsonCodec.deserialize(mixed);
        assertThat(loaded).hasSize(1);
        assertThat(loaded.get(0).id()).isEqualTo("ok-1");
    }

    @Test
    @DisplayName("Should serialize API portfolio response with lots array")
    void shouldSerializeApiResponse() {
        String empty = PortfolioJsonCodec.serializePortfolioResponse(List.of());
        assertThat(empty).isEqualTo("{\"lots\":[]}");

        HoldingLot lot = new HoldingLot("lot-1", "TCS.NS", 1.0, 500.0, "2026-10-01", null, 100L, 200L);
        assertThat(lot.notes()).isEqualTo("");

        String lotJson = PortfolioJsonCodec.serializeLot(lot);
        assertThat(lotJson).contains("\"quantity\":1.0").contains("\"buyPrice\":500.0").contains("\"notes\":\"\"");

        String response = PortfolioJsonCodec.serializePortfolioResponse(List.of(lot));
        assertThat(response).isEqualTo("{\"lots\":[" + lotJson + "]}");
    }

    @Test
    @DisplayName("Should preserve >4 decimal fractional precision in API JSON")
    void shouldPreserveFractionalPrecision() {
        HoldingLot fractionalLot = new HoldingLot("lot-frac", "AAPL", 1.12346, 225.123456, "2026-11-01", "", 100L, 200L);

        assertThat(PortfolioJsonCodec.serializeLot(fractionalLot))
            .contains("\"quantity\":1.12346")
            .contains("\"buyPrice\":225.123456");
    }
}
