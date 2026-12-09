package market.portfolio.tax;

import market.portfolio.HoldingLot;

import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneOffset;
import java.time.format.DateTimeParseException;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;

/**
 * Shared FIFO lot allocation, holding-period split, domestic vs foreign asset rule selection,
 * capital gains calculation, and LTCG wait projection used by per-country {@link TaxCalculator} modules.
 */
final class TaxCalculationSupport {

    static final double EPSILON = 1e-9;

    record CountryRuleConfig(
        TaxCountryInfo countryInfo,
        int longTermThresholdMonths,
        double shortTermRate,
        double longTermRate,
        double longTermRateWithoutExemption,
        double annualLtcgExemption,
        double cessRate,
        boolean shortTermLossOffsetsLongTerm,
        boolean longTermLossOffsetsShortTerm,
        boolean foreignAsset,
        boolean splitByHoldingPeriod,
        boolean longTermReliefAvailable,
        boolean taxApplies,
        String taxRegimeLabel,
        String primaryTaxLabel,
        String longTermTaxLabel,
        String projectionLabel,
        String appliedRuleSummary,
        String foreignNotice
    ) {}

    private TaxCalculationSupport() {
    }

    static TaxEstimateResult calculate(TaxEstimateRequest request, CountryRuleConfig domesticCfg, CountryRuleConfig foreignCfg) {
        if (request == null) {
            throw new IllegalArgumentException("TaxEstimateRequest must not be null");
        }
        String exchangeCountry = TaxCountryRegistry.inferExchangeCountry(request.symbol());
        String domicileCode = domesticCfg.countryInfo().countryCode();
        boolean isForeign = !domicileCode.equals(exchangeCountry);
        CountryRuleConfig cfg = (isForeign && foreignCfg != null) ? foreignCfg : domesticCfg;
        return calculateWithConfig(request, cfg, exchangeCountry, isForeign);
    }

    private static TaxEstimateResult calculateWithConfig(
        TaxEstimateRequest request,
        CountryRuleConfig cfg,
        String exchangeCountry,
        boolean isForeign
    ) {
        if (request.lots().isEmpty()) {
            throw new IllegalArgumentException("No holding lots found for " + request.symbol());
        }
        if (!Double.isFinite(request.sellPrice()) || request.sellPrice() <= 0) {
            throw new IllegalArgumentException("Sell price must be a positive number");
        }
        if (!Double.isFinite(request.sellQuantity()) || request.sellQuantity() <= 0) {
            throw new IllegalArgumentException("Sell quantity must be a positive number");
        }

        double totalAvailable = 0.0;
        for (HoldingLot lot : request.lots()) {
            if (lot == null || !Double.isFinite(lot.quantity()) || lot.quantity() <= 0) {
                throw new IllegalArgumentException("All holding lots must have a positive finite quantity");
            }
            if (!Double.isFinite(lot.buyPrice()) || lot.buyPrice() < 0) {
                throw new IllegalArgumentException("All holding lots must have a valid finite buy price");
            }
            totalAvailable += lot.quantity();
        }
        if (request.sellQuantity() > totalAvailable + EPSILON) {
            throw new IllegalArgumentException(
                "Sell quantity " + request.sellQuantity() + " exceeds held quantity " + totalAvailable
            );
        }

        List<HoldingLot> fifoLots = request.lots().stream()
            .sorted(Comparator.comparing(TaxCalculationSupport::resolveBuyDate)
                .thenComparingLong(HoldingLot::createdAtEpochMs)
                .thenComparing(HoldingLot::id))
            .toList();

        double remainingToSell = request.sellQuantity();
        List<AllocatedLot> allocated = new ArrayList<>();
        LocalDate maxLtcgEligibleDate = request.sellDate();

        double stQty = 0.0;
        double stAmount = 0.0;
        double stCost = 0.0;
        double stPositiveGainSum = 0.0;

        double ltQty = 0.0;
        double ltAmount = 0.0;
        double ltCost = 0.0;
        double ltPositiveGainSum = 0.0;

        for (HoldingLot lot : fifoLots) {
            if (remainingToSell <= EPSILON) {
                break;
            }
            LocalDate buyDate = resolveBuyDate(lot);
            if (request.sellDate().isBefore(buyDate)) {
                throw new IllegalArgumentException(
                    "Sell date (" + request.sellDate() + ") cannot be before lot buy date (" + buyDate + ")"
                );
            }

            double takeQty = Math.min(lot.quantity(), remainingToSell);
            if (lot.quantity() - remainingToSell <= EPSILON && remainingToSell >= lot.quantity() - EPSILON) {
                takeQty = lot.quantity();
            }
            remainingToSell = Math.max(0.0, remainingToSell - takeQty);

            long holdingDays = ChronoUnit.DAYS.between(buyDate, request.sellDate());
            LocalDate lotLtcgDate = buyDate.plusMonths(cfg.longTermThresholdMonths()).plusDays(1);
            boolean isLongTerm = request.sellDate().isAfter(buyDate.plusMonths(cfg.longTermThresholdMonths()));
            String term = isLongTerm ? "LONG_TERM" : "SHORT_TERM";
            long lotDaysUntilLtcg = isLongTerm
                ? 0L
                : Math.max(0L, ChronoUnit.DAYS.between(request.sellDate(), lotLtcgDate));
            if (!isLongTerm && lotLtcgDate.isAfter(maxLtcgEligibleDate)) {
                maxLtcgEligibleDate = lotLtcgDate;
            }

            double sellAmt = takeQty * request.sellPrice();
            double cost = takeQty * lot.buyPrice();
            double gain = sellAmt - cost;

            if (isLongTerm) {
                ltQty += takeQty;
                ltAmount += sellAmt;
                ltCost += cost;
                if (gain > 0) {
                    ltPositiveGainSum += gain;
                }
            } else {
                stQty += takeQty;
                stAmount += sellAmt;
                stCost += cost;
                if (gain > 0) {
                    stPositiveGainSum += gain;
                }
            }

            allocated.add(new AllocatedLot(
                lot.id(), buyDate.toString(), takeQty, lot.buyPrice(),
                request.sellPrice(), sellAmt, cost, gain, holdingDays, term, isLongTerm,
                lotDaysUntilLtcg, lotLtcgDate.toString()
            ));
        }

        double stGain = stAmount - stCost;
        double ltGain = ltAmount - ltCost;

        double stTaxableGain = stGain;
        if (cfg.longTermLossOffsetsShortTerm() && stTaxableGain > 0 && ltGain < 0) {
            stTaxableGain = Math.max(0.0, stTaxableGain + ltGain);
        }
        double stBaseTax = stTaxableGain > 0 ? stTaxableGain * cfg.shortTermRate() : 0.0;
        double stCess = request.includeCess() ? stBaseTax * cfg.cessRate() : 0.0;
        double stTotalTax = stBaseTax + stCess;

        double ltGainAfterOffset = (cfg.shortTermLossOffsetsLongTerm() && ltGain > 0 && stGain < 0)
            ? Math.max(0.0, ltGain + stGain)
            : ltGain;

        double effectiveLtRate = request.applyExemption() ? cfg.longTermRate() : cfg.longTermRateWithoutExemption();
        double ltExemptionApplied = (ltGainAfterOffset > 0 && request.applyExemption() && cfg.annualLtcgExemption() > 0)
            ? Math.min(ltGainAfterOffset, cfg.annualLtcgExemption())
            : 0.0;
        double ltTaxableGain = ltGainAfterOffset > 0
            ? Math.max(0.0, ltGainAfterOffset - ltExemptionApplied)
            : 0.0;
        double ltBaseTax = ltTaxableGain * effectiveLtRate;
        double ltCess = request.includeCess() ? ltBaseTax * cfg.cessRate() : 0.0;
        double ltTotalTax = ltBaseTax + ltCess;

        List<LotTaxBreakdown> lotBreakdowns = new ArrayList<>(allocated.size());
        for (AllocatedLot item : allocated) {
            double lotTax = 0.0;
            if (item.gain() > 0) {
                if (item.isLongTerm() && ltTotalTax > 0 && ltPositiveGainSum > 0) {
                    lotTax = ltTotalTax * (item.gain() / ltPositiveGainSum);
                } else if (!item.isLongTerm() && stTotalTax > 0 && stPositiveGainSum > 0) {
                    lotTax = stTotalTax * (item.gain() / stPositiveGainSum);
                }
            }
            lotBreakdowns.add(new LotTaxBreakdown(
                item.lotId(), item.buyDate(), item.quantity(), item.buyPrice(),
                item.sellPrice(), item.sellAmount(), item.costBasis(), item.gain(),
                item.holdingDays(), item.term(), item.daysUntilLtcg(), item.ltcgEligibleDate(), lotTax
            ));
        }

        double totalSellAmount = stAmount + ltAmount;
        double totalCost = stCost + ltCost;
        double totalGain = totalSellAmount - totalCost;
        double totalTax = stTotalTax + ltTotalTax;
        double netProceeds = totalSellAmount - totalTax;
        double stNetPayout = stAmount - stTotalTax;
        double ltNetPayout = ltAmount - ltTotalTax;
        double stNetProfit = stNetPayout - stCost;
        double ltNetProfit = ltNetPayout - ltCost;
        double netProfitAfterTax = netProceeds - totalCost;

        long projectedDaysRemaining = stQty > EPSILON
            ? Math.max(0L, ChronoUnit.DAYS.between(request.sellDate(), maxLtcgEligibleDate))
            : 0L;
        String projectedEligibleDate = stQty > EPSILON
            ? maxLtcgEligibleDate.toString()
            : request.sellDate().toString();
        double projExemption = (totalGain > 0 && request.applyExemption() && cfg.annualLtcgExemption() > 0)
            ? Math.min(totalGain, cfg.annualLtcgExemption())
            : 0.0;
        double projTaxableGain = totalGain > 0 ? Math.max(0.0, totalGain - projExemption) : 0.0;
        double projBaseTax = projTaxableGain * effectiveLtRate;
        double projCess = request.includeCess() ? projBaseTax * cfg.cessRate() : 0.0;
        double projectedLtcgTotalTax = projBaseTax + projCess;
        double projectedLtcgNetPayout = totalSellAmount - projectedLtcgTotalTax;
        double projectedLtcgTaxSavings = totalTax - projectedLtcgTotalTax;

        if (!cfg.longTermReliefAvailable()) {
            // Regimes without a holding-period benefit (0% tax, or a flat rate) have no LTCG wait projection.
            projectedEligibleDate = request.sellDate().toString();
            projectedDaysRemaining = 0L;
            projectedLtcgTotalTax = totalTax;
            projectedLtcgNetPayout = netProceeds;
            projectedLtcgTaxSavings = 0.0;
        }
        double projectedLtcgNetProfit = projectedLtcgNetPayout - totalCost;

        String domicileWarning = buildDomicileWarning(request.symbol(), exchangeCountry, isForeign, cfg);

        TaxCountryInfo info = cfg.countryInfo();
        return new TaxEstimateResult(
            info.countryCode(),
            info.countryName(),
            request.symbol(),
            info.defaultCurrency(),
            exchangeCountry,
            isForeign,
            cfg.appliedRuleSummary(),
            domicileWarning,
            request.sellDate(),
            request.sellPrice(),
            stQty + ltQty,
            stQty,
            stAmount,
            stCost,
            stGain,
            stBaseTax,
            stCess,
            stTotalTax,
            stNetPayout,
            ltQty,
            ltAmount,
            ltCost,
            ltGain,
            ltExemptionApplied,
            ltTaxableGain,
            ltBaseTax,
            ltCess,
            ltTotalTax,
            ltNetPayout,
            totalSellAmount,
            totalCost,
            totalGain,
            totalTax,
            netProceeds,
            projectedEligibleDate,
            projectedDaysRemaining,
            projectedLtcgTotalTax,
            projectedLtcgNetPayout,
            projectedLtcgTaxSavings,
            lotBreakdowns,
            cfg.taxRegimeLabel(),
            cfg.primaryTaxLabel(),
            cfg.longTermTaxLabel(),
            cfg.projectionLabel(),
            cfg.splitByHoldingPeriod(),
            cfg.longTermReliefAvailable(),
            cfg.taxApplies(),
            stNetProfit,
            ltNetProfit,
            netProfitAfterTax,
            projectedLtcgNetProfit
        );
    }

    private static String buildDomicileWarning(
        String symbol,
        String exchangeCountry,
        boolean isForeign,
        CountryRuleConfig cfg
    ) {
        if (!isForeign) {
            return "";
        }
        TaxCountryInfo info = cfg.countryInfo();
        String where = exchangeCountry.isEmpty() ? "an unrecognized/non-domestic market" : exchangeCountry;
        return "Foreign Asset Rules (" + info.countryName() + " Domicile): " + symbol
            + " trades in " + where + ". " + cfg.foreignNotice();
    }

    private static LocalDate resolveBuyDate(HoldingLot lot) {
        if (lot.buyDate() != null && !lot.buyDate().isBlank()) {
            String raw = lot.buyDate().trim();
            try {
                return LocalDate.parse(raw);
            } catch (DateTimeParseException e) {
                throw new IllegalArgumentException("Invalid lot buyDate: " + raw + ". Expected YYYY-MM-DD.");
            }
        }
        return Instant.ofEpochMilli(lot.createdAtEpochMs()).atZone(ZoneOffset.UTC).toLocalDate();
    }

    private record AllocatedLot(
        String lotId,
        String buyDate,
        double quantity,
        double buyPrice,
        double sellPrice,
        double sellAmount,
        double costBasis,
        double gain,
        long holdingDays,
        String term,
        boolean isLongTerm,
        long daysUntilLtcg,
        String ltcgEligibleDate
    ) {}
}
