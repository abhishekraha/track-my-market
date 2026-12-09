package market.portfolio.tax;

import market.portfolio.HoldingLot;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.time.LocalDate;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.within;

class MultiCountryTaxCalculatorsTest {

    @Test
    @DisplayName("US: should tax STCG @ 24%, LTCG >12m @ 15%, offset losses bidirectionally, and project LTCG wait")
    void shouldCalculateUsCapitalGainsTax() {
        UsTaxCalculator us = new UsTaxCalculator();
        HoldingLot ltLot = new HoldingLot("us-lt", "AAPL", 10.0, 150.0, "2024-01-10", "", 100L, 100L);
        HoldingLot stLot = new HoldingLot("us-st", "AAPL", 10.0, 200.0, "2026-06-01", "", 200L, 200L);

        // Sell on 2026-12-09 @ 250:
        // LT gain = 1000 * 15% = 150 -> net payout 2500 - 150 = 2350
        // ST gain = 500 * 24% = 120 -> net payout 2500 - 120 = 2380
        // Wait until 2027-06-02 (175 days): all 1500 @ 15% = 225 -> saves 45
        TaxEstimateResult res = us.estimate(new TaxEstimateRequest(
            "US", "AAPL", List.of(ltLot, stLot), 250.0, LocalDate.of(2026, 12, 9), 20.0, true, false
        ));

        assertThat(res.countryCode()).isEqualTo("US");
        assertThat(res.domicileWarning()).isEmpty();
        assertThat(res.shortTermTotalTax()).isCloseTo(120.0, within(0.01));
        assertThat(res.shortTermNetPayout()).isCloseTo(2380.0, within(0.01));
        assertThat(res.longTermTotalTax()).isCloseTo(150.0, within(0.01));
        assertThat(res.longTermNetPayout()).isCloseTo(2350.0, within(0.01));
        assertThat(res.totalTax()).isCloseTo(270.0, within(0.01));
        assertThat(res.netProceedsAfterTax()).isCloseTo(4730.0, within(0.01));
        assertThat(res.netProfitAfterTax()).isCloseTo(1230.0, within(0.01));
        assertThat(res.shortTermNetProfit()).isCloseTo(380.0, within(0.01));
        assertThat(res.longTermNetProfit()).isCloseTo(850.0, within(0.01));
        assertThat(res.projectedLtcgEligibleDate()).isEqualTo("2027-06-02");
        assertThat(res.projectedLtcgDaysRemaining()).isEqualTo(175L);
        assertThat(res.projectedLtcgTotalTax()).isCloseTo(225.0, within(0.01));
        assertThat(res.projectedLtcgTaxSavings()).isCloseTo(45.0, within(0.01));
        assertThat(res.projectedLtcgNetProfit()).isCloseTo(1275.0, within(0.01));
        assertThat(res.splitByHoldingPeriod()).isTrue();
        assertThat(res.taxApplies()).isTrue();
        assertThat(res.primaryTaxLabel()).contains("Short-Term");
        assertThat(res.longTermTaxLabel()).contains("Long-Term");

        // US allows LTCL to offset STCG
        HoldingLot ltLoss = new HoldingLot("l1", "AAPL", 10.0, 300.0, "2024-01-01", "", 1L, 1L);
        HoldingLot stGain = new HoldingLot("l2", "AAPL", 10.0, 150.0, "2026-06-01", "", 2L, 2L);
        TaxEstimateResult offset = us.estimate(new TaxEstimateRequest(
            "US", "AAPL", List.of(ltLoss, stGain), 200.0, LocalDate.of(2026, 12, 9), 20.0, true, false
        ));
        assertThat(offset.totalGain()).isCloseTo(-500.0, within(0.01));
        assertThat(offset.totalTax()).isEqualTo(0.0);
    }

    @Test
    @DisplayName("Dubai / UAE: should compute 0% STCG and LTCG tax and full proceeds payout")
    void shouldCalculateUaeZeroTax() {
        UaeTaxCalculator uae = new UaeTaxCalculator();
        HoldingLot lot = new HoldingLot("ae-1", "EMAAR.DU", 100.0, 8.0, "2026-06-01", "", 100L, 100L);

        TaxEstimateResult res = uae.estimate(new TaxEstimateRequest(
            "AE", "EMAAR.DU", List.of(lot), 12.0, LocalDate.of(2026, 12, 9), 100.0, true, false
        ));

        assertThat(res.countryCode()).isEqualTo("AE");
        assertThat(res.domicileWarning()).isEmpty();
        assertThat(res.shortTermGain()).isCloseTo(400.0, within(0.01));
        assertThat(res.totalTax()).isEqualTo(0.0);
        assertThat(res.netProceedsAfterTax()).isCloseTo(1200.0, within(0.01));
        assertThat(res.netProfitAfterTax()).isCloseTo(400.0, within(0.01));
        assertThat(res.projectedLtcgTaxSavings()).isEqualTo(0.0);
        assertThat(res.projectedLtcgNetProfit()).isCloseTo(400.0, within(0.01));
        // UAE has no dual-term capital gains model: a single 0% tax line only.
        assertThat(res.splitByHoldingPeriod()).isFalse();
        assertThat(res.longTermReliefAvailable()).isFalse();
        assertThat(res.taxApplies()).isFalse();
        assertThat(res.primaryTaxLabel()).isEqualTo("Capital Gains Tax");
        assertThat(res.longTermTaxLabel()).isEmpty();
    }

    @Test
    @DisplayName("Russia: should apply 36-month holding threshold, 13% NDFL <=36m, and 0% >36m exemption")
    void shouldCalculateRussiaThreeYearRule() {
        RussiaTaxCalculator ru = new RussiaTaxCalculator();
        HoldingLot lt3Yr = new HoldingLot("ru-lt", "SBER.ME", 100.0, 200.0, "2023-12-01", "", 100L, 100L);
        HoldingLot st2Yr = new HoldingLot("ru-st", "SBER.ME", 100.0, 250.0, "2024-12-09", "", 200L, 200L);

        // On 2026-12-09 @ 300:
        // ru-lt (bought 2023-12-01, >36m) -> LONG_TERM @ 0%
        // ru-st (bought 2024-12-09, 24m <= 36m) -> SHORT_TERM @ 13% on 5,000 = 650
        // Eligible for 3yr LTCG on 2027-12-10 (366 days later)
        TaxEstimateResult res = ru.estimate(new TaxEstimateRequest(
            "RU", "SBER.ME", List.of(lt3Yr, st2Yr), 300.0, LocalDate.of(2026, 12, 9), 200.0, true, false
        ));

        assertThat(res.countryCode()).isEqualTo("RU");
        assertThat(res.domicileWarning()).isEmpty();
        assertThat(res.longTermQuantity()).isEqualTo(100.0);
        assertThat(res.longTermTotalTax()).isEqualTo(0.0);
        assertThat(res.shortTermQuantity()).isEqualTo(100.0);
        assertThat(res.shortTermTotalTax()).isCloseTo(650.0, within(0.01));
        assertThat(res.netProceedsAfterTax()).isCloseTo(60_000.0 - 650.0, within(0.01));
        assertThat(res.projectedLtcgEligibleDate()).isEqualTo("2027-12-10");
        assertThat(res.projectedLtcgDaysRemaining()).isEqualTo(366L);
        assertThat(res.projectedLtcgTotalTax()).isEqualTo(0.0);
        assertThat(res.projectedLtcgTaxSavings()).isCloseTo(650.0, within(0.01));
        assertThat(res.netProfitAfterTax()).isCloseTo(14_350.0, within(0.01));
        // Russia has no "LTCG" tax type: it is NDFL plus a 3-year holding exemption.
        assertThat(res.splitByHoldingPeriod()).isTrue();
        assertThat(res.longTermReliefAvailable()).isTrue();
        assertThat(res.primaryTaxLabel()).contains("NDFL");
        assertThat(res.longTermTaxLabel()).contains("3-Year");
        assertThat(res.longTermTaxLabel()).doesNotContain("LTCG");
        assertThat(res.projectionLabel()).contains("3-Year");

        // Foreign US stock under Russia domicile does NOT get 3-year 0% Art. 219.1 exemption
        HoldingLot foreignUsLot = new HoldingLot("ru-us", "AAPL", 10.0, 100.0, "2020-01-01", "", 1L, 1L);
        TaxEstimateResult foreignRuRes = ru.estimate(new TaxEstimateRequest(
            "RU", "AAPL", List.of(foreignUsLot), 200.0, LocalDate.of(2026, 12, 9), 10.0, true, false
        ));
        assertThat(foreignRuRes.foreignAsset()).isTrue();
        assertThat(foreignRuRes.longTermTotalTax()).isCloseTo(130.0, within(0.01)); // 13% NDFL applies
        assertThat(foreignRuRes.domicileWarning()).contains("Foreign Asset Rules");
        // Foreign securities under Russia are a flat NDFL: no LTCG bucket and no wait projection.
        assertThat(foreignRuRes.splitByHoldingPeriod()).isFalse();
        assertThat(foreignRuRes.longTermReliefAvailable()).isFalse();
        assertThat(foreignRuRes.primaryTaxLabel()).contains("NDFL");
        assertThat(foreignRuRes.longTermTaxLabel()).isEmpty();
        assertThat(foreignRuRes.projectedLtcgTaxSavings()).isEqualTo(0.0);
        assertThat(foreignRuRes.netProfitAfterTax()).isCloseTo(870.0, within(0.01));
        assertThat(foreignRuRes.projectedLtcgNetProfit()).isCloseTo(870.0, within(0.01));
    }
}
