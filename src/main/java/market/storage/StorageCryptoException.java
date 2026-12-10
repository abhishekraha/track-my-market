package market.storage;

/**
 * Unchecked exception thrown when storage encryption, decryption, or key management fails.
 */
public class StorageCryptoException extends RuntimeException {

    public StorageCryptoException(String message) {
        super(message);
    }

    public StorageCryptoException(String message, Throwable cause) {
        super(message, cause);
    }
}
