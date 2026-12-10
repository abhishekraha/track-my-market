package market.storage.crypto;

import market.storage.StorageCryptoException;

import javax.crypto.SecretKey;
import javax.crypto.SecretKeyFactory;
import javax.crypto.spec.PBEKeySpec;
import javax.crypto.spec.SecretKeySpec;
import java.io.IOException;
import java.nio.file.AtomicMoveNotSupportedException;
import java.nio.file.FileAlreadyExistsException;
import java.nio.file.FileSystems;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.nio.file.attribute.AclEntry;
import java.nio.file.attribute.AclEntryPermission;
import java.nio.file.attribute.AclEntryType;
import java.nio.file.attribute.AclFileAttributeView;
import java.nio.file.attribute.PosixFilePermissions;
import java.nio.file.attribute.UserPrincipal;
import java.security.GeneralSecurityException;
import java.security.SecureRandom;
import java.util.Arrays;
import java.util.EnumSet;
import java.util.List;

/**
 * Resolves the 256-bit AES key used by storage encryption.
 * <p>
 * In passphrase mode (explicit passphrase, {@code market.storage.key} system property, or
 * {@code MARKET_STORAGE_KEY} environment variable), keys are derived per envelope via
 * PBKDF2-HMAC-SHA256 (310,000 iterations). Otherwise, a persistent 32-byte random master key is
 * loaded from or generated into {@code keyFilePath} with owner-only permissions.
 */
public final class MachineKeyStore {

    public static final Path DEFAULT_KEY_FILE = Path.of("data", ".master.key");
    public static final String ENV_STORAGE_KEY = "MARKET_STORAGE_KEY";
    public static final String PROP_STORAGE_KEY = "market.storage.key";

    private static final String KDF_ALGORITHM = "PBKDF2WithHmacSHA256";
    private static final int PBKDF2_ITERATIONS = 310_000;
    private static final int KEY_BITS = 256;
    private static final int KEY_BYTES = 32;
    private static final int SALT_BYTES = 16;
    private static final SecureRandom SECURE_RANDOM = new SecureRandom();

    private final Path keyFilePath;
    private final char[] passphraseChars;
    private final Object fileLock = new Object();
    private volatile SecretKey cachedFileKey;

    public MachineKeyStore() {
        this(DEFAULT_KEY_FILE, null);
    }

    public MachineKeyStore(Path keyFilePath, String explicitPassphrase) {
        this.keyFilePath = keyFilePath != null ? keyFilePath : DEFAULT_KEY_FILE;
        String resolved = resolvePassphrase(explicitPassphrase);
        this.passphraseChars = resolved != null ? resolved.toCharArray() : null;
    }

    public boolean isPassphraseMode() {
        return passphraseChars != null;
    }

    public SecretKey resolveKey(byte[] salt) {
        if (salt == null || salt.length != SALT_BYTES) {
            throw new StorageCryptoException("Salt must be " + SALT_BYTES + " bytes");
        }
        if (isPassphraseMode()) {
            return deriveKeyFromPassphrase(salt);
        }
        return loadOrCreateFileKey();
    }

    @Override
    public String toString() {
        return "MachineKeyStore[mode=" + (isPassphraseMode() ? "passphrase" : "keyfile") + "]";
    }

    private SecretKey deriveKeyFromPassphrase(byte[] salt) {
        char[] charsCopy = Arrays.copyOf(passphraseChars, passphraseChars.length);
        PBEKeySpec spec = new PBEKeySpec(charsCopy, salt, PBKDF2_ITERATIONS, KEY_BITS);
        byte[] derived = null;
        try {
            SecretKeyFactory factory = SecretKeyFactory.getInstance(KDF_ALGORITHM);
            derived = factory.generateSecret(spec).getEncoded();
            return new SecretKeySpec(derived, "AES");
        } catch (GeneralSecurityException e) {
            throw new StorageCryptoException("Failed to derive AES key from passphrase", e);
        } finally {
            Arrays.fill(charsCopy, '\0');
            spec.clearPassword();
            if (derived != null) {
                Arrays.fill(derived, (byte) 0);
            }
        }
    }

    private SecretKey loadOrCreateFileKey() {
        SecretKey key = cachedFileKey;
        if (key != null) {
            return key;
        }
        synchronized (fileLock) {
            key = cachedFileKey;
            if (key != null) {
                return key;
            }
            try {
                if (Files.exists(keyFilePath)) {
                    key = readExistingKey(keyFilePath);
                } else {
                    key = generateAndPersistKey();
                }
                cachedFileKey = key;
                return key;
            } catch (IOException e) {
                throw new StorageCryptoException("Failed to access machine key file: " + keyFilePath, e);
            }
        }
    }

    private static SecretKey readExistingKey(Path path) throws IOException {
        byte[] raw = Files.readAllBytes(path);
        try {
            if (raw.length != KEY_BYTES) {
                throw new StorageCryptoException(
                    "Invalid machine key length in " + path + ": expected " + KEY_BYTES + " bytes, got " + raw.length
                );
            }
            return new SecretKeySpec(raw, "AES");
        } finally {
            Arrays.fill(raw, (byte) 0);
        }
    }

    private SecretKey generateAndPersistKey() throws IOException {
        Path absolutePath = keyFilePath.toAbsolutePath();
        Path parent = absolutePath.getParent();
        if (parent != null) {
            Files.createDirectories(parent);
        }

        byte[] raw = new byte[KEY_BYTES];
        SECURE_RANDOM.nextBytes(raw);
        Path tempFile = Files.createTempFile(parent != null ? parent : Path.of("."), ".master.key.", ".tmp");
        try {
            Files.write(tempFile, raw);
            applyOwnerOnlyPermissions(tempFile);
            try {
                Files.move(tempFile, absolutePath, StandardCopyOption.ATOMIC_MOVE);
            } catch (AtomicMoveNotSupportedException e) {
                Files.move(tempFile, absolutePath);
            }
            applyOwnerOnlyPermissions(absolutePath);
            return new SecretKeySpec(raw, "AES");
        } catch (FileAlreadyExistsException e) {
            return readExistingKey(absolutePath);
        } finally {
            Arrays.fill(raw, (byte) 0);
            Files.deleteIfExists(tempFile);
        }
    }

    private static void applyOwnerOnlyPermissions(Path path) {
        try {
            if (FileSystems.getDefault().supportedFileAttributeViews().contains("posix")) {
                Files.setPosixFilePermissions(path, PosixFilePermissions.fromString("rw-------"));
                return;
            }
            AclFileAttributeView aclView = Files.getFileAttributeView(path, AclFileAttributeView.class);
            if (aclView != null) {
                UserPrincipal owner = Files.getOwner(path);
                AclEntry ownerOnly = AclEntry.newBuilder()
                    .setType(AclEntryType.ALLOW)
                    .setPrincipal(owner)
                    .setPermissions(EnumSet.allOf(AclEntryPermission.class))
                    .build();
                aclView.setAcl(List.of(ownerOnly));
            }
        } catch (IOException | UnsupportedOperationException ignored) {
            // Best-effort permission hardening on restricted or virtual filesystems.
        }
    }

    private static String resolvePassphrase(String explicitPassphrase) {
        if (explicitPassphrase != null && !explicitPassphrase.isBlank()) {
            return explicitPassphrase;
        }
        String prop = System.getProperty(PROP_STORAGE_KEY);
        if (prop != null && !prop.isBlank()) {
            return prop;
        }
        String env = System.getenv(ENV_STORAGE_KEY);
        if (env != null && !env.isBlank()) {
            return env;
        }
        return null;
    }
}
