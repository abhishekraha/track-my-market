package market.storage;

/**
 * Conflict resolution strategy when migrating local encrypted data into PostgreSQL.
 */
public enum MigrationStrategy {
    MERGE,
    REPLACE
}
