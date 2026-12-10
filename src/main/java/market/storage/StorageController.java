package market.storage;

import market.alert.AlertJsonCodec;

import java.util.Locale;
import java.util.Map;
import java.util.Objects;

import static market.alert.AlertJsonCodec.escapeJson;
import static market.alert.AlertJsonCodec.getString;

/**
 * REST JSON controller for {@code /api/storage/*} endpoints.
 * Handles status inspection, PostgreSQL connection testing, encrypted credential updates,
 * and local-to-PostgreSQL migration with strict boundary validation and secret masking.
 */
public class StorageController {

    private final StorageManager storageManager;

    public StorageController(StorageManager storageManager) {
        this.storageManager = Objects.requireNonNull(storageManager, "storageManager must not be null");
    }

    public String handleGetStatusJson() {
        StorageManager.StorageStatus status = storageManager.status();
        StringBuilder sb = new StringBuilder(256);
        sb.append("{\"success\":true")
          .append(",\"mode\":\"").append(escapeJson(status.mode().name())).append('"')
          .append(",\"watchlistCount\":").append(status.watchlistCount())
          .append(",\"lotCount\":").append(status.lotCount())
          .append(",\"postgresConfigured\":").append(status.postgresConfigured())
          .append(",\"postgres\":");
        appendMaskedPostgres(sb, status.maskedPostgres());
        sb.append(",\"lastMigrationEpochMs\":").append(status.lastMigrationEpochMs())
          .append('}');
        return sb.toString();
    }

    public String handleTestPostgresJson(String bodyJson) {
        PostgresCredentials creds = parseOptionalCredentials(bodyJson, true);
        storageManager.testPostgresConnection(creds);
        return "{\"success\":true,\"connected\":true}";
    }

    public String handleSavePostgresConfigJson(String bodyJson) {
        PostgresCredentials creds = parseOptionalCredentials(bodyJson, false);
        storageManager.savePostgresCredentials(creds);
        PostgresCredentials masked = storageManager.loadSavedCredentials()
            .map(PostgresCredentials::masked)
            .orElseGet(creds::masked);

        StringBuilder sb = new StringBuilder(256);
        sb.append("{\"success\":true,\"postgresConfigured\":true,\"postgres\":");
        appendMaskedPostgres(sb, masked);
        sb.append('}');
        return sb.toString();
    }

    public String handleMigrateJson(String bodyJson) {
        Map<String, Object> root = parseRequiredObject(bodyJson);
        MigrationStrategy strategy = parseStrategy(root);
        PostgresCredentials creds = hasConnectionFields(root) ? parseCredentials(root) : null;

        StorageManager.MigrationResult result = storageManager.migrateLocalToPostgres(creds, strategy);
        return "{\"success\":true"
            + ",\"mode\":\"" + escapeJson(result.mode().name()) + "\""
            + ",\"strategy\":\"" + escapeJson(result.strategy().name()) + "\""
            + ",\"watchlistCount\":" + result.watchlistCount()
            + ",\"lotCount\":" + result.lotCount()
            + ",\"migratedAtEpochMs\":" + result.migratedAtEpochMs()
            + "}";
    }

    private static PostgresCredentials parseOptionalCredentials(String bodyJson, boolean allowEmptyBody) {
        if (allowEmptyBody && (bodyJson == null || bodyJson.isBlank())) {
            return null;
        }
        Map<String, Object> root = parseRequiredObject(bodyJson);
        if (allowEmptyBody && !hasConnectionFields(root)) {
            return null;
        }
        return parseCredentials(root);
    }

    private static Map<String, Object> parseRequiredObject(String bodyJson) {
        if (bodyJson == null || bodyJson.isBlank()) {
            throw new IllegalArgumentException("Request body must be a JSON object");
        }
        try {
            Map<String, Object> root = AlertJsonCodec.parseJsonObject(bodyJson);
            if (root == null) {
                throw new IllegalArgumentException("Request body must be a JSON object");
            }
            return root;
        } catch (IllegalArgumentException e) {
            throw e;
        } catch (RuntimeException e) {
            throw new IllegalArgumentException("Invalid JSON request body", e);
        }
    }

    private static boolean hasConnectionFields(Map<String, Object> root) {
        return root.containsKey("host")
            || root.containsKey("port")
            || root.containsKey("database")
            || root.containsKey("username")
            || root.containsKey("password")
            || root.containsKey("sslMode")
            || root.containsKey("schema");
    }

    private static PostgresCredentials parseCredentials(Map<String, Object> root) {
        String host = getString(root, "host", "");
        int port = parsePort(root.get("port"));
        String database = getString(root, "database", "");
        String username = getString(root, "username", "");
        String password = getString(root, "password", "");
        String sslMode = getString(root, "sslMode", PostgresCredentials.DEFAULT_SSL_MODE);
        String schema = getString(root, "schema", PostgresCredentials.DEFAULT_SCHEMA);

        return new PostgresCredentials(host, port, database, username, password, sslMode, schema);
    }

    private static int parsePort(Object rawPort) {
        if (rawPort == null) {
            return PostgresCredentials.DEFAULT_PORT;
        }
        if (rawPort instanceof Number n) {
            long val = n.longValue();
            if (val < 1 || val > 65535) {
                throw new IllegalArgumentException("PostgreSQL port must be between 1 and 65535");
            }
            return (int) val;
        }
        if (rawPort instanceof String s) {
            if (s.isBlank()) {
                return PostgresCredentials.DEFAULT_PORT;
            }
            try {
                int val = Integer.parseInt(s.trim());
                if (val < 1 || val > 65535) {
                    throw new IllegalArgumentException("PostgreSQL port must be between 1 and 65535");
                }
                return val;
            } catch (NumberFormatException e) {
                throw new IllegalArgumentException("PostgreSQL port must be a valid integer", e);
            }
        }
        throw new IllegalArgumentException("PostgreSQL port must be a valid integer");
    }

    private static MigrationStrategy parseStrategy(Map<String, Object> root) {
        Object raw = root.get("strategy");
        if (raw == null) {
            return MigrationStrategy.MERGE;
        }
        if (!(raw instanceof String s) || s.isBlank()) {
            throw new IllegalArgumentException("Invalid migration strategy: expected MERGE or REPLACE");
        }
        try {
            return MigrationStrategy.valueOf(s.trim().toUpperCase(Locale.ROOT));
        } catch (IllegalArgumentException e) {
            throw new IllegalArgumentException(
                "Invalid migration strategy '" + s + "': expected MERGE or REPLACE",
                e
            );
        }
    }

    private static void appendMaskedPostgres(StringBuilder sb, PostgresCredentials masked) {
        if (masked == null) {
            sb.append("null");
            return;
        }
        sb.append("{\"host\":\"").append(escapeJson(masked.host()))
          .append("\",\"port\":").append(masked.port())
          .append(",\"database\":\"").append(escapeJson(masked.database()))
          .append("\",\"username\":\"").append(escapeJson(masked.username()))
          .append("\",\"password\":\"").append(escapeJson(PostgresCredentials.MASKED_PASSWORD))
          .append("\",\"sslMode\":\"").append(escapeJson(masked.sslMode()))
          .append("\",\"schema\":\"").append(escapeJson(masked.schema()))
          .append("\"}");
    }
}
