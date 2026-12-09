package market.portfolio.tax;

import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;

/**
 * Thread-safe registry of country-specific {@link TaxCalculator} modules.
 * Adding a new country (such as US) requires implementing {@link TaxCalculator}
 * and registering it here.
 */
public class TaxCountryRegistry {

    private final Map<String, TaxCalculator> calculators = new LinkedHashMap<>();
    private final Map<String, TaxCountryInfo> countryCatalog = new LinkedHashMap<>();

    public TaxCountryRegistry() {
        registerCalculator(new IndiaTaxCalculator());
        registerPlaceholder(new TaxCountryInfo(
            "US",
            "United States",
            false,
            "USD",
            0.0,
            0.0,
            0.0,
            0.0,
            "United States capital gains tax module is planned next (short-term ordinary income vs 0%/15%/20% long-term >12 months)."
        ));
    }

    public final synchronized void registerCalculator(TaxCalculator calculator) {
        Objects.requireNonNull(calculator, "calculator must not be null");
        TaxCountryInfo info = Objects.requireNonNull(calculator.countryInfo(), "countryInfo must not be null");
        if (info.countryCode() == null || info.countryCode().isBlank()) {
            throw new IllegalArgumentException("countryCode must not be blank");
        }
        if (!info.supported()) {
            throw new IllegalArgumentException("Registered TaxCalculator must report supported=true");
        }
        String code = info.countryCode().trim().toUpperCase(Locale.ROOT);
        calculators.put(code, calculator);
        countryCatalog.put(code, info);
    }

    public final synchronized void registerPlaceholder(TaxCountryInfo info) {
        Objects.requireNonNull(info, "info must not be null");
        if (info.countryCode() == null || info.countryCode().isBlank()) {
            throw new IllegalArgumentException("countryCode must not be blank");
        }
        String code = info.countryCode().trim().toUpperCase(Locale.ROOT);
        countryCatalog.putIfAbsent(code, info);
    }

    /**
     * Returns all configured countries (supported and planned) in display order.
     */
    public synchronized List<TaxCountryInfo> listCountries() {
        return Collections.unmodifiableList(new ArrayList<>(countryCatalog.values()));
    }

    /**
     * Resolves an active {@link TaxCalculator} for the given ISO country code.
     *
     * @throws IllegalArgumentException if the country is unknown or not yet implemented
     */
    public synchronized TaxCalculator requireCalculator(String countryCode) {
        if (countryCode == null || countryCode.isBlank()) {
            throw new IllegalArgumentException("Missing required parameter: countryCode");
        }
        String normalized = countryCode.trim().toUpperCase(Locale.ROOT);
        TaxCalculator calc = calculators.get(normalized);
        if (calc != null) {
            return calc;
        }
        TaxCountryInfo placeholder = countryCatalog.get(normalized);
        if (placeholder != null) {
            throw new IllegalArgumentException(
                "Tax calculator for " + placeholder.countryName() + " (" + normalized + ") is not yet implemented."
            );
        }
        throw new IllegalArgumentException("Unsupported tax domicile country: " + normalized);
    }

    /**
     * Infers the ISO 3166-1 alpha-2 exchange jurisdiction code from a stock ticker suffix.
     */
    public static String inferExchangeCountry(String symbol) {
        if (symbol == null || symbol.isBlank()) {
            return "";
        }
        String sym = symbol.trim().toUpperCase(Locale.ROOT);
        if (sym.endsWith(".NS") || sym.endsWith(".BO") || sym.endsWith(".IN")) return "IN";
        if (sym.endsWith(".L") || sym.endsWith(".LON")) return "GB";
        if (sym.endsWith(".TO") || sym.endsWith(".V")) return "CA";
        if (sym.endsWith(".T")) return "JP";
        if (sym.endsWith(".SS") || sym.endsWith(".SZ")) return "CN";
        if (sym.endsWith(".SA")) return "BR";
        if (sym.endsWith(".DE") || sym.endsWith(".F")) return "DE";
        if (sym.endsWith(".PA")) return "FR";
        if (sym.endsWith(".HK")) return "HK";
        if (sym.endsWith(".AX")) return "AU";
        if (sym.endsWith(".SW")) return "CH";
        if (sym.endsWith(".KS") || sym.endsWith(".KQ")) return "KR";
        if (sym.endsWith(".US") || sym.endsWith(".A") || sym.endsWith(".B")) return "US";
        if (!sym.contains(".") && !sym.contains("-")) return "US";
        return "";
    }
}
