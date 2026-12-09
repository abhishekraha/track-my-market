package market.portfolio.tax;

import market.portfolio.HoldingLot;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.time.LocalDate;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.assertj.core.api.Assertions.within;

class IndiaTaxCalculatorTest {

    private final IndiaTaxCalculator calculator = new IndiaTaxCalculator();

    @Test
    @DisplayName("Should split stock lots into STCG (<=12 mo @ 20%) and LTCG (>12 mo @ 12.5% above 1.25L exemption) with 4% cess")
    void shouldSplitShortTermAndLongTermAndCalculateIndiaTax() {
        HoldingLot ltLot = new HoldingLot("lt-1", "RELIANCE.NS", 100.0, 1000.0, "2024-06-01", "", 100L, 100L);
        HoldingLot stLot = new HoldingLot("st-1", "RELIANCE.NS", 50.0, 2000.0, "2026-06-01", "", 200L, 200L);

        // Sell date 2026-12-09 at 2800.0:
        // LT lot: 100 * 2800 = 280,000 amount, 100,000 cost, 180,000 gain.
        //   Exemption = 125,000 -> taxable LT gain = 55,000 -> base tax = 6,875 -> +4% cess (275) = 7,150
        // ST lot: 50 * 2800 = 140,000 amount, 100,000 cost, 40,000 gain.
        //   Base tax = 8,000 -> +4% cess (320) = 8,320
        TaxEstimateResult res = calculator.estimate(new TaxEstimateRequest(
            "IN", "RELIANCE.NS", List.of(stLot, ltLot), 2800.0, LocalDate.of(2026, 12, 9), 150.0, true, true
        ));

        assertThat(res.countryCode()).isEqualTo("IN");
        assertThat(res.currency()).isEqualTo("INR");
        assertThat(res.domicileWarning()).isEmpty();

        assertThat(res.shortTermQuantity()).isEqualTo(50.0);
        assertThat(res.shortTermAmount()).isCloseTo(140_000.0, within(0.01));
        assertThat(res.shortTermGain()).isCloseTo(40_000.0, within(0.01));
        assertThat(res.shortTermBaseTax()).isCloseTo(8_000.0, within(0.01));
        assertThat(res.shortTermCess()).isCloseTo(320.0, within(0.01));
        assertThat(res.shortTermTotalTax()).isCloseTo(8_320.0, within(0.01));

        assertThat(res.longTermQuantity()).isEqualTo(100.0);
        assertThat(res.longTermAmount()).isCloseTo(280_000.0, within(0.01));
        assertThat(res.longTermGain()).isCloseTo(180_000.0, within(0.01));
        assertThat(res.longTermExemptionApplied()).isCloseTo(125_000.0, within(0.01));
        assertThat(res.longTermTaxableGain()).isCloseTo(55_000.0, within(0.01));
        assertThat(res.longTermBaseTax()).isCloseTo(6_875.0, within(0.01));
        assertThat(res.longTermCess()).isCloseTo(275.0, within(0.01));
        assertThat(res.longTermTotalTax()).isCloseTo(7_150.0, within(0.01));

        assertThat(res.totalSellAmount()).isCloseTo(420_000.0, within(0.01));
        assertThat(res.totalTax()).isCloseTo(15_470.0, within(0.01));
        assertThat(res.netProceedsAfterTax()).isCloseTo(404_530.0, within(0.01));
        assertThat(res.shortTermNetPayout()).isCloseTo(140_000.0 - 8_320.0, within(0.01));
        assertThat(res.longTermNetPayout()).isCloseTo(280_000.0 - 7_150.0, within(0.01));
        // If ST lot (bought 2026-06-01) waits until 2027-06-02 (>12 mo), total gain 220,000 -> 95,000 taxable @ 12.5% + 4% cess = 12,350
        assertThat(res.projectedLtcgEligibleDate()).isEqualTo("2027-06-02");
        assertThat(res.projectedLtcgDaysRemaining()).isEqualTo(175L);
        assertThat(res.projectedLtcgTotalTax()).isCloseTo(12_350.0, within(0.01));
        assertThat(res.projectedLtcgNetPayout()).isCloseTo(420_000.0 - 12_350.0, within(0.01));
        assertThat(res.projectedLtcgTaxSavings()).isCloseTo(15_470.0 - 12_350.0, within(0.01));
        assertThat(res.lots()).hasSize(2);
        // FIFO sorts oldest first: lt-1 (0 days pending) then st-1 (175 days pending until 2027-06-02)
        assertThat(res.lots().get(0).daysUntilLtcg()).isEqualTo(0L);
        assertThat(res.lots().get(1).daysUntilLtcg()).isEqualTo(175L);
        assertThat(res.lots().get(1).ltcgEligibleDate()).isEqualTo("2027-06-02");
    }

    @Test
    @DisplayName("Should classify exact 12-month boundary as STCG and +1 day as LTCG, and allocate FIFO for partial sells")
    void shouldUseFifoAndExact12MonthBoundary() {
        HoldingLot older = new HoldingLot("l1", "TCS.NS", 10.0, 3000.0, "2025-12-09", "", 100L, 100L);
        HoldingLot newer = new HoldingLot("l2", "TCS.NS", 10.0, 3200.0, "2026-06-01", "", 200L, 200L);

        // Exactly 12 months on 2026-12-09 -> SHORT_TERM
        TaxEstimateResult boundary = calculator.estimate(new TaxEstimateRequest(
            "IN", "TCS.NS", List.of(newer, older), 3500.0, LocalDate.of(2026, 12, 9), 12.0, false, false
        ));
        assertThat(boundary.shortTermQuantity()).isEqualTo(12.0);
        assertThat(boundary.longTermQuantity()).isEqualTo(0.0);
        // FIFO: 10 from older (gain 5000) + 2 from newer (gain 600) = 5600 * 20% = 1120
        assertThat(boundary.shortTermGain()).isCloseTo(5_600.0, within(0.01));
        assertThat(boundary.shortTermTotalTax()).isCloseTo(1_120.0, within(0.01));

        // 1 day later on 2026-12-10 -> older is LONG_TERM, newer is SHORT_TERM
        TaxEstimateResult nextDay = calculator.estimate(new TaxEstimateRequest(
            "IN", "TCS.NS", List.of(newer, older), 3500.0, LocalDate.of(2026, 12, 10), 12.0, false, false
        ));
        assertThat(nextDay.longTermQuantity()).isEqualTo(10.0);
        assertThat(nextDay.shortTermQuantity()).isEqualTo(2.0);
    }

    @Test
    @DisplayName("Should charge zero tax on capital losses and emit domicile warning for non-Indian stocks")
    void shouldHandleLossesAndDomicileMismatchWarning() {
        HoldingLot usLot = new HoldingLot("us-1", "AAPL", 10.0, 250.0, "2026-01-01", "", 100L, 100L);

        TaxEstimateResult res = calculator.estimate(new TaxEstimateRequest(
            "IN", "AAPL", List.of(usLot), 200.0, LocalDate.of(2026, 12, 9), 10.0, true, true
        ));

        assertThat(res.totalGain()).isCloseTo(-500.0, within(0.01));
        assertThat(res.totalTax()).isEqualTo(0.0);
        assertThat(res.netProceedsAfterTax()).isCloseTo(2000.0, within(0.01));
        assertThat(res.exchangeCountryCode()).isEqualTo("US");
        assertThat(res.foreignAsset()).isTrue();
        assertThat(res.domicileWarning()).contains("Foreign Asset Rules").contains("AAPL").contains("US");
    }

    @Test
    @DisplayName("Should apply Indian foreign-asset rules (24-month LTCG, 30% STCG slab, no 1.25L exemption) to US stocks")
    void shouldApplyIndiaForeignAssetRulesToUsStocks() {
        // 18 months held (2025-06-01 -> 2026-12-09): STCG for foreign stock (<= 24m) @ 30% slab!
        HoldingLot stForeign = new HoldingLot("us-18m", "AAPL", 10.0, 200.0, "2025-06-01", "", 100L, 100L);
        // 30 months held (2024-06-01 -> 2026-12-09): LTCG for foreign stock (> 24m) @ 12.5% with NO 1.25L exemption
        HoldingLot ltForeign = new HoldingLot("us-30m", "AAPL", 10.0, 150.0, "2024-06-01", "", 50L, 50L);

        TaxEstimateResult res = calculator.estimate(new TaxEstimateRequest(
            "IN", "AAPL", List.of(stForeign, ltForeign), 300.0, LocalDate.of(2026, 12, 9), 20.0, true, false
        ));

        assertThat(res.foreignAsset()).isTrue();
        assertThat(res.shortTermQuantity()).isEqualTo(10.0);
        assertThat(res.shortTermGain()).isCloseTo(1000.0, within(0.01));
        assertThat(res.shortTermTotalTax()).isCloseTo(300.0, within(0.01)); // 30% slab, not 20%
        assertThat(res.longTermQuantity()).isEqualTo(10.0);
        assertThat(res.longTermGain()).isCloseTo(1500.0, within(0.01));
        assertThat(res.longTermExemptionApplied()).isEqualTo(0.0); // No Sec 112A 1.25L exemption on foreign stocks
        assertThat(res.longTermTotalTax()).isCloseTo(187.5, within(0.01)); // 12.5% of 1500
        assertThat(res.projectedLtcgEligibleDate()).isEqualTo("2027-06-02"); // 24 months + 1 day from 2025-06-01
    }

    @Test
    @DisplayName("Should reject sell date before lot buy date or sell quantity exceeding holdings")
    void shouldRejectInvalidSellDateOrOversell() {
        HoldingLot lot = new HoldingLot("l1", "INFY.NS", 5.0, 1500.0, "2026-12-01", "", 100L, 100L);

        assertThatThrownBy(() -> calculator.estimate(new TaxEstimateRequest(
            "IN", "INFY.NS", List.of(lot), 1600.0, LocalDate.of(2026, 11, 30), 5.0, true, true
        ))).isInstanceOf(IllegalArgumentException.class);

        assertThatThrownBy(() -> calculator.estimate(new TaxEstimateRequest(
            "IN", "INFY.NS", List.of(lot), 1600.0, LocalDate.of(2026, 12, 9), 6.0, true, true
        ))).isInstanceOf(IllegalArgumentException.class);
    }

    @Test
    @DisplayName("Should apply Section 70 STCL offset against LTCG, not LTCL against STCG, and sum per-lot tax cleanly")
    void shouldOffsetShortTermLossAgainstLongTermGainAndHandleLeapYearBoundary() {
        HoldingLot ltGainLot = new HoldingLot("lt-g", "RELIANCE.NS", 100.0, 1000.0, "2024-02-29", "", 100L, 100L);
        HoldingLot stLossLot = new HoldingLot("st-l", "RELIANCE.NS", 50.0, 3000.0, "2026-06-01", "", 200L, 200L);

        // Sell at 2600.0 on 2026-12-09:
        // LT gain = 160,000; ST loss = -20,000 -> STCL offsets LTCG => net LT = 140,000 -> -125,000 exemption = 15,000 * 12.5% = 1,875
        TaxEstimateResult offsetRes = calculator.estimate(new TaxEstimateRequest(
            "IN", "RELIANCE.NS", List.of(ltGainLot, stLossLot), 2600.0, LocalDate.of(2026, 12, 9), 150.0, true, false
        ));
        assertThat(offsetRes.shortTermTotalTax()).isEqualTo(0.0);
        assertThat(offsetRes.longTermExemptionApplied()).isCloseTo(125_000.0, within(0.01));
        assertThat(offsetRes.longTermTaxableGain()).isCloseTo(15_000.0, within(0.01));
        assertThat(offsetRes.longTermTotalTax()).isCloseTo(1_875.0, within(0.01));

        // Leap year boundary: bought 2024-02-29, 2024-02-29.plusMonths(12) == 2025-02-28 -> STCG on 2025-02-28, LTCG on 2025-03-01
        TaxEstimateResult onAnniv = calculator.estimate(new TaxEstimateRequest(
            "IN", "RELIANCE.NS", List.of(ltGainLot), 1200.0, LocalDate.of(2025, 2, 28), 100.0, false, false
        ));
        assertThat(onAnniv.shortTermQuantity()).isEqualTo(100.0);
        assertThat(onAnniv.longTermQuantity()).isEqualTo(0.0);

        TaxEstimateResult afterAnniv = calculator.estimate(new TaxEstimateRequest(
            "IN", "RELIANCE.NS", List.of(ltGainLot), 1200.0, LocalDate.of(2025, 3, 1), 100.0, false, false
        ));
        assertThat(afterAnniv.longTermQuantity()).isEqualTo(100.0);

        // LTCL does NOT offset STCG
        HoldingLot ltLossLot = new HoldingLot("lt-loss", "TCS.NS", 10.0, 4000.0, "2024-01-01", "", 100L, 100L);
        HoldingLot stGainLot = new HoldingLot("st-gain", "TCS.NS", 10.0, 3000.0, "2026-06-01", "", 200L, 200L);
        TaxEstimateResult noReverseOffset = calculator.estimate(new TaxEstimateRequest(
            "IN", "TCS.NS", List.of(ltLossLot, stGainLot), 3500.0, LocalDate.of(2026, 12, 9), 20.0, false, false
        ));
        assertThat(noReverseOffset.shortTermTotalTax()).isCloseTo(1_000.0, within(0.01));
        assertThat(noReverseOffset.longTermTotalTax()).isEqualTo(0.0);
    }

    @Test
    @DisplayName("Should verify domicile warnings for .BO (none), .DE, BRK.B, and unrecognized exchanges")
    void shouldCheckDomicileWarningsAcrossExchanges() {
        HoldingLot bo = new HoldingLot("bo", "RELIANCE.BO", 1.0, 1000.0, "2026-01-01", "", 1L, 1L);
        assertThat(calculator.estimate(new TaxEstimateRequest(
            "IN", "RELIANCE.BO", List.of(bo), 1100.0, LocalDate.of(2026, 12, 9), 1.0, true, true
        )).domicileWarning()).isEmpty();

        HoldingLot de = new HoldingLot("de", "SAP.DE", 1.0, 200.0, "2026-01-01", "", 1L, 1L);
        TaxEstimateResult deRes = calculator.estimate(new TaxEstimateRequest(
            "IN", "SAP.DE", List.of(de), 210.0, LocalDate.of(2026, 12, 9), 1.0, true, true
        ));
        assertThat(deRes.exchangeCountryCode()).isEqualTo("DE");
        assertThat(deRes.foreignAsset()).isTrue();
        assertThat(deRes.domicileWarning()).contains("Foreign Asset Rules").contains("DE");

        HoldingLot brk = new HoldingLot("brk", "BRK.B", 1.0, 400.0, "2026-01-01", "", 1L, 1L);
        TaxEstimateResult brkRes = calculator.estimate(new TaxEstimateRequest(
            "IN", "BRK.B", List.of(brk), 420.0, LocalDate.of(2026, 12, 9), 1.0, true, true
        ));
        assertThat(brkRes.exchangeCountryCode()).isEqualTo("US");
        assertThat(brkRes.foreignAsset()).isTrue();
        assertThat(brkRes.domicileWarning()).contains("US");
    }
}
