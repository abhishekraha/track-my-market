package market.storage;

/**
 * Supported durable storage backends for watchlist and portfolio data.
 */
public enum StorageMode {
    LOCAL_ENCRYPTED,
    POSTGRES
}
