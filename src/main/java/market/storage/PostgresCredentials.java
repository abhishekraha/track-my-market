package market.storage;

import java.util.Locale;
import java.util.Set;
import java.util.regex.Pattern;

/**
 * PostgreSQL connection credentials with boundary validation, JDBC URL formatting,
 * and secret masking for safe display/logging.
 */
public record PostgresCredentials(
    String host,
    int port,
    String database,
    String username,
    String password,
    String sslMode,
    String schema
) {

    public static final int DEFAULT_PORT = 5432;
    public static final String DEFAULT_SSL_MODE = "prefer";
    public static final String DEFAULT_SCHEMA = "public";
    public static final String MASKED_PASSWORD = "********";

    private static final Set<String> VALID_SSL_MODES = Set.of(
        "disable", "allow", "prefer", "require", "verify-ca", "verify-full"
    );
    private static final Pattern VALID_SCHEMA_PATTERN = Pattern.compile("^[a-zA-Z_][a-zA-Z0-9_]*$");

    public PostgresCredentials {
        host = host == null ? "" : host.trim();
        database = database == null ? "" : database.trim();
        username = username == null ? "" : username.trim();
        password = password == null ? "" : password;
        sslMode = (sslMode == null || sslMode.isBlank())
            ? DEFAULT_SSL_MODE
            : sslMode.trim().toLowerCase(Locale.ROOT);
        schema = (schema == null || schema.isBlank())
            ? DEFAULT_SCHEMA
            : schema.trim();
    }

    /**
     * Validates all connection fields and throws {@link IllegalArgumentException} with an actionable message
     * if any field is missing, out of range, or malformed.
     */
    public void validate() {
        if (host.isBlank()) {
            throw new IllegalArgumentException("PostgreSQL host must not be blank");
        }
        if (port < 1 || port > 65535) {
            throw new IllegalArgumentException("PostgreSQL port must be between 1 and 65535");
        }
        if (database.isBlank()) {
            throw new IllegalArgumentException("PostgreSQL database must not be blank");
        }
        if (username.isBlank()) {
            throw new IllegalArgumentException("PostgreSQL username must not be blank");
        }
        if (!VALID_SSL_MODES.contains(sslMode)) {
            throw new IllegalArgumentException(
                "Invalid PostgreSQL sslMode '" + sslMode + "': expected one of disable, allow, prefer, require, verify-ca, verify-full"
            );
        }
        if (!VALID_SCHEMA_PATTERN.matcher(schema).matches()) {
            throw new IllegalArgumentException(
                "Invalid PostgreSQL schema '" + schema + "': must match ^[a-zA-Z_][a-zA-Z0-9_]*$"
            );
        }
    }

    /**
     * Builds the PostgreSQL JDBC connection URL for these credentials.
     */
    public String jdbcUrl() {
        return "jdbc:postgresql://" + host + ":" + port + "/" + database + "?sslmode=" + sslMode;
    }

    /**
     * Returns a copy of these credentials with the password replaced by {@code "********"}.
     */
    public PostgresCredentials masked() {
        return new PostgresCredentials(host, port, database, username, MASKED_PASSWORD, sslMode, schema);
    }

    @Override
    public String toString() {
        return "PostgresCredentials[host=" + host
            + ", port=" + port
            + ", database=" + database
            + ", username=" + username
            + ", password=" + MASKED_PASSWORD
            + ", sslMode=" + sslMode
            + ", schema=" + schema
            + "]";
    }
}
