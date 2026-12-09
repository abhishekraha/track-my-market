package market.portfolio.tax;

import market.portfolio.HoldingLot;
import market.portfolio.PortfolioController;
import market.portfolio.PortfolioRepository;

import java.time.LocalDate;
import java.util.List;
import java.util.Map;
import java.util.Objects;

import static market.alert.AlertJsonCodec.escapeJson;

/**
 * REST controller exposing country tax metadata and capital gains estimation:
 * - GET  /api/portfolio/tax/countries
 * - POST /api/portfolio/tax/estimate
 */
public class TaxController {

    private final PortfolioRepository repository;
    private final TaxCountryRegistry registry;

    public TaxController(PortfolioRepository repository) {
        this(repository, new TaxCountryRegistry());
    }

    public TaxController(PortfolioRepository repository, TaxCountryRegistry registry) {
        this.repository = Objects.requireNonNull(repository, "repository must not be null");
        this.registry = Objects.requireNonNull(registry, "registry must not be null");
    }

    /**
     * Handles GET /api/portfolio/tax/countries.
     */
    public String handleGetCountriesJson() {
        List<TaxCountryInfo> countries = registry.listCountries();
        StringBuilder sb = new StringBuilder(512);
        sb.append("{\"countries\":[");
        for (int i = 0; i < countries.size(); i++) {
            if (i > 0) sb.append(",");
            TaxCountryInfo c = countries.get(i);
            sb.append("{\"countryCode\":\"").append(escapeJson(c.countryCode()))
              .append("\",\"countryName\":\"").append(escapeJson(c.countryName()))
              .append("\",\"supported\":").append(c.supported())
              .append(",\"defaultCurrency\":\"").append(escapeJson(c.defaultCurrency()))
              .append("\",\"annualLtcgExemption\":").append(c.annualLtcgExemption())
              .append(",\"shortTermRatePct\":").append(c.shortTermRatePct())
              .append(",\"longTermRatePct\":").append(c.longTermRatePct())
              .append(",\"cessRatePct\":").append(c.cessRatePct())
              .append(",\"rulesSummary\":\"").append(escapeJson(c.rulesSummary()))
              .append("\"}");
        }
        sb.append("]}");
        return sb.toString();
    }

    /**
     * Handles POST /api/portfolio/tax/estimate.
     */
    public String handleEstimateTaxJson(String bodyJson) {
        Map<String, Object> map = PortfolioController.parseBody(bodyJson);

        String countryCode = PortfolioController.requireString(
            map, "countryCode", "Missing required parameter: countryCode"
        );
        TaxCalculator calculator = registry.requireCalculator(countryCode);

        String lotId = PortfolioController.parseOptionalString(map, "lotId", "").trim();
        List<HoldingLot> targetLots;
        String symbol;

        if (!lotId.isEmpty()) {
            HoldingLot lot = repository.getLot(lotId);
            if (lot == null) {
                throw new IllegalArgumentException("Holding lot not found: " + lotId);
            }
            String providedSym = PortfolioController.parseOptionalString(map, "symbol", "");
            if (!providedSym.isBlank()) {
                String normalizedSym = PortfolioController.validateSymbol(providedSym);
                if (!normalizedSym.equalsIgnoreCase(lot.symbol())) {
                    throw new IllegalArgumentException(
                        "Symbol mismatch: lot " + lotId + " belongs to " + lot.symbol() + ", not " + normalizedSym
                    );
                }
            }
            symbol = lot.symbol();
            targetLots = List.of(lot);
        } else {
            symbol = PortfolioController.validateSymbol(
                PortfolioController.requireString(map, "symbol", "Missing required parameter: symbol")
            );
            targetLots = repository.getAllLots().stream()
                .filter(l -> symbol.equalsIgnoreCase(l.symbol()))
                .toList();
            if (targetLots.isEmpty()) {
                throw new IllegalArgumentException("No holding lots found for " + symbol);
            }
        }

        double totalAvailable = targetLots.stream().mapToDouble(HoldingLot::quantity).sum();
        double sellPrice = PortfolioController.parseRequiredPositiveDouble(map, "sellPrice", "Sell price");
        double sellQuantity = PortfolioController.parseOptionalPositiveDouble(
            map, "quantity", totalAvailable, "Sell quantity"
        );
        LocalDate sellDate = LocalDate.parse(
            PortfolioController.parseOptionalIsoDate(map, "sellDate", LocalDate.now().toString())
        );
        boolean applyExemption = parseOptionalBoolean(map, "applyExemption", true);
        boolean includeCess = parseOptionalBoolean(map, "includeCess", true);

        TaxEstimateResult result = calculator.estimate(new TaxEstimateRequest(
            calculator.countryInfo().countryCode(),
            symbol,
            targetLots,
            sellPrice,
            sellDate,
            sellQuantity,
            applyExemption,
            includeCess
        ));

        return "{\"success\":true,\"estimate\":" + serializeResult(result) + "}";
    }

    private static String serializeResult(TaxEstimateResult r) {
        StringBuilder sb = new StringBuilder(1024);
        sb.append("{\"countryCode\":\"").append(escapeJson(r.countryCode()))
          .append("\",\"countryName\":\"").append(escapeJson(r.countryName()))
          .append("\",\"symbol\":\"").append(escapeJson(r.symbol()))
          .append("\",\"currency\":\"").append(escapeJson(r.currency()))
          .append("\",\"exchangeCountryCode\":\"").append(escapeJson(r.exchangeCountryCode()))
          .append("\",\"foreignAsset\":").append(r.foreignAsset())
          .append(",\"appliedRuleSummary\":\"").append(escapeJson(r.appliedRuleSummary()))
          .append("\",\"domicileWarning\":\"").append(escapeJson(r.domicileWarning()))
          .append("\",\"taxRegimeLabel\":\"").append(escapeJson(r.taxRegimeLabel()))
          .append("\",\"primaryTaxLabel\":\"").append(escapeJson(r.primaryTaxLabel()))
          .append("\",\"longTermTaxLabel\":\"").append(escapeJson(r.longTermTaxLabel()))
          .append("\",\"projectionLabel\":\"").append(escapeJson(r.projectionLabel()))
          .append("\",\"splitByHoldingPeriod\":").append(r.splitByHoldingPeriod())
          .append(",\"longTermReliefAvailable\":").append(r.longTermReliefAvailable())
          .append(",\"taxApplies\":").append(r.taxApplies())
          .append(",\"sellDate\":\"").append(escapeJson(r.sellDate().toString()))
          .append("\",\"sellPrice\":").append(r.sellPrice())
          .append(",\"requestedQuantity\":").append(r.requestedQuantity())
          .append(",\"shortTermQuantity\":").append(r.shortTermQuantity())
          .append(",\"shortTermAmount\":").append(r.shortTermAmount())
          .append(",\"shortTermCost\":").append(r.shortTermCost())
          .append(",\"shortTermGain\":").append(r.shortTermGain())
          .append(",\"shortTermBaseTax\":").append(r.shortTermBaseTax())
          .append(",\"shortTermCess\":").append(r.shortTermCess())
          .append(",\"shortTermTotalTax\":").append(r.shortTermTotalTax())
          .append(",\"shortTermNetPayout\":").append(r.shortTermNetPayout())
          .append(",\"shortTermNetProfit\":").append(r.shortTermNetProfit())
          .append(",\"longTermQuantity\":").append(r.longTermQuantity())
          .append(",\"longTermAmount\":").append(r.longTermAmount())
          .append(",\"longTermCost\":").append(r.longTermCost())
          .append(",\"longTermGain\":").append(r.longTermGain())
          .append(",\"longTermExemptionApplied\":").append(r.longTermExemptionApplied())
          .append(",\"longTermTaxableGain\":").append(r.longTermTaxableGain())
          .append(",\"longTermBaseTax\":").append(r.longTermBaseTax())
          .append(",\"longTermCess\":").append(r.longTermCess())
          .append(",\"longTermTotalTax\":").append(r.longTermTotalTax())
          .append(",\"longTermNetPayout\":").append(r.longTermNetPayout())
          .append(",\"longTermNetProfit\":").append(r.longTermNetProfit())
          .append(",\"totalSellAmount\":").append(r.totalSellAmount())
          .append(",\"totalCost\":").append(r.totalCost())
          .append(",\"totalGain\":").append(r.totalGain())
          .append(",\"totalTax\":").append(r.totalTax())
          .append(",\"netProceedsAfterTax\":").append(r.netProceedsAfterTax())
          .append(",\"netProfitAfterTax\":").append(r.netProfitAfterTax())
          .append(",\"projectedLtcgEligibleDate\":\"").append(escapeJson(r.projectedLtcgEligibleDate()))
          .append("\",\"projectedLtcgDaysRemaining\":").append(r.projectedLtcgDaysRemaining())
          .append(",\"projectedLtcgTotalTax\":").append(r.projectedLtcgTotalTax())
          .append(",\"projectedLtcgNetPayout\":").append(r.projectedLtcgNetPayout())
          .append(",\"projectedLtcgTaxSavings\":").append(r.projectedLtcgTaxSavings())
          .append(",\"projectedLtcgNetProfit\":").append(r.projectedLtcgNetProfit())
          .append(",\"lots\":[");
        for (int i = 0; i < r.lots().size(); i++) {
            if (i > 0) sb.append(",");
            LotTaxBreakdown b = r.lots().get(i);
            sb.append("{\"lotId\":\"").append(escapeJson(b.lotId()))
              .append("\",\"buyDate\":\"").append(escapeJson(b.buyDate()))
              .append("\",\"quantity\":").append(b.quantity())
              .append(",\"buyPrice\":").append(b.buyPrice())
              .append(",\"sellPrice\":").append(b.sellPrice())
              .append(",\"sellAmount\":").append(b.sellAmount())
              .append(",\"costBasis\":").append(b.costBasis())
              .append(",\"gain\":").append(b.gain())
              .append(",\"holdingDays\":").append(b.holdingDays())
              .append(",\"term\":\"").append(escapeJson(b.term()))
              .append("\",\"daysUntilLtcg\":").append(b.daysUntilLtcg())
              .append(",\"ltcgEligibleDate\":\"").append(escapeJson(b.ltcgEligibleDate()))
              .append("\",\"estimatedTax\":").append(b.estimatedTax())
              .append("}");
        }
        sb.append("]}");
        return sb.toString();
    }

    private static boolean parseOptionalBoolean(Map<String, Object> map, String key, boolean defaultValue) {
        Object val = map.get(key);
        if (val == null) {
            return defaultValue;
        }
        if (val instanceof Boolean b) {
            return b;
        }
        if (val instanceof String s) {
            String trimmed = s.trim();
            if ("true".equalsIgnoreCase(trimmed)) return true;
            if ("false".equalsIgnoreCase(trimmed)) return false;
        }
        throw new IllegalArgumentException(key + " must be a boolean");
    }
}
