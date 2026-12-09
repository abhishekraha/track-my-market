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
 * India listed-equity capital gains tax estimator (Finance Act 2024 rules):
 * - Holding period <= 12 calendar months: Short-Term Capital Gain (STCG) taxed at 20%
 * - Holding period > 12 calendar months: Long-Term Capital Gain (LTCG) taxed at 12.5% above Rs. 1,25,000 annual exemption
 * - Section 70 loss offset: net Short-Term Capital Loss (STCL) offsets positive Long-Term Capital Gain (LTCG);
 *   Long-Term Capital Loss (LTCL) does not offset STCG
 * - Optional 4% Health & Education Cess on tax payable
 */
public class IndiaTaxCalculator implements TaxCalculator {

    public static final String COUNTRY_CODE = "IN";
    public static final double STCG_RATE = 0.20;
    public static final double LTCG_RATE = 0.125;
    public static final double LTCG_ANNUAL_EXEMPTION = 125_000.0;
    public static final double CESS_RATE = 0.04;
    private static final double EPSILON = 1e-9;

    private static final TaxCountryInfo INFO = new TaxCountryInfo(
        COUNTRY_CODE,
        "India",
        true,
        "INR",
        LTCG_ANNUAL_EXEMPTION,
        STCG_RATE * 100.0,
        LTCG_RATE * 100.0,
        CESS_RATE * 100.0,
        "Listed equity (Post-Jul 2024): <=12 months STCG @ 20%; >12 months LTCG @ 12.5% above ₹1,25,000 exemption; STCL offsets LTCG; optional 4% cess."
    );

    @Override
    public TaxCountryInfo countryInfo() {
        return INFO;
    }

    @Override
    public TaxEstimateResult estimate(TaxEstimateRequest request) {
        if (request == null) {
            throw new IllegalArgumentException("TaxEstimateRequest must not be null");
        }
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
            .sorted(Comparator.comparing(IndiaTaxCalculator::resolveBuyDate)
                .thenComparingLong(HoldingLot::createdAtEpochMs)
                .thenComparing(HoldingLot::id))
            .toList();

        double remainingToSell = request.sellQuantity();
        List<AllocatedLot> allocated = new ArrayList<>();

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
            boolean isLongTerm = request.sellDate().isAfter(buyDate.plusMonths(12));
            String term = isLongTerm ? "LONG_TERM" : "SHORT_TERM";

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
                request.sellPrice(), sellAmt, cost, gain, holdingDays, term, isLongTerm
            ));
        }

        double stGain = stAmount - stCost;
        double stBaseTax = stGain > 0 ? stGain * STCG_RATE : 0.0;
        double stCess = request.includeCess() ? stBaseTax * CESS_RATE : 0.0;
        double stTotalTax = stBaseTax + stCess;

        double ltGain = ltAmount - ltCost;
        // Section 70: net Short-Term Capital Loss can offset positive Long-Term Capital Gain
        double ltGainAfterStclOffset = (ltGain > 0 && stGain < 0)
            ? Math.max(0.0, ltGain + stGain)
            : ltGain;

        double ltExemptionApplied = (ltGainAfterStclOffset > 0 && request.applyExemption())
            ? Math.min(ltGainAfterStclOffset, LTCG_ANNUAL_EXEMPTION)
            : 0.0;
        double ltTaxableGain = ltGainAfterStclOffset > 0
            ? Math.max(0.0, ltGainAfterStclOffset - ltExemptionApplied)
            : 0.0;
        double ltBaseTax = ltTaxableGain * LTCG_RATE;
        double ltCess = request.includeCess() ? ltBaseTax * CESS_RATE : 0.0;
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
                item.holdingDays(), item.term(), lotTax
            ));
        }

        double totalSellAmount = stAmount + ltAmount;
        double totalCost = stCost + ltCost;
        double totalGain = totalSellAmount - totalCost;
        double totalTax = stTotalTax + ltTotalTax;
        double netProceeds = totalSellAmount - totalTax;

        String exchangeCountry = TaxCountryRegistry.inferExchangeCountry(request.symbol());
        String domicileWarning = buildDomicileWarning(request.symbol(), exchangeCountry);

        return new TaxEstimateResult(
            INFO.countryCode(),
            INFO.countryName(),
            request.symbol(),
            INFO.defaultCurrency(),
            exchangeCountry,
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
            ltQty,
            ltAmount,
            ltCost,
            ltGain,
            ltExemptionApplied,
            ltTaxableGain,
            ltBaseTax,
            ltCess,
            ltTotalTax,
            totalSellAmount,
            totalCost,
            totalGain,
            totalTax,
            netProceeds,
            lotBreakdowns
        );
    }

    private static String buildDomicileWarning(String symbol, String exchangeCountry) {
        if (COUNTRY_CODE.equals(exchangeCountry)) {
            return "";
        }
        String where = exchangeCountry.isEmpty() ? "an unrecognized/non-Indian market" : exchangeCountry;
        return "Domicile mismatch: " + symbol + " trades in " + where
            + " while tax domicile is set to India (IN). Indian resident tax on foreign/non-domestic equities differs from domestic listed equity rules (24-month LTCG threshold, slab/DTAA, and INR conversion).";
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
        boolean isLongTerm
    ) {}
}
