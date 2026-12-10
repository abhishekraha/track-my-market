package market.storage.crypto;

import market.storage.StorageCryptoException;

import javax.crypto.Cipher;
import javax.crypto.SecretKey;
import javax.crypto.spec.GCMParameterSpec;
import java.nio.charset.StandardCharsets;
import java.security.GeneralSecurityException;
import java.security.SecureRandom;
import java.util.Arrays;

/**
 * Authenticated AES-256-GCM envelope cipher using the binary format:
 * {@code [4B magic "TMM1"][1B version=1][16B salt][12B IV][AES/GCM/NoPadding ciphertext + 16B tag]}.
 */
public final class AesGcmCipher {

    private static final byte[] MAGIC = "TMM1".getBytes(StandardCharsets.US_ASCII);
    private static final byte VERSION = 1;
    private static final int SALT_LENGTH = 16;
    private static final int IV_LENGTH = 12;
    private static final int TAG_LENGTH_BITS = 128;
    private static final int TAG_LENGTH_BYTES = TAG_LENGTH_BITS / 8;
    private static final int HEADER_LENGTH = MAGIC.length + 1 + SALT_LENGTH + IV_LENGTH;
    private static final int MIN_ENVELOPE_LENGTH = HEADER_LENGTH + TAG_LENGTH_BYTES;
    private static final String TRANSFORMATION = "AES/GCM/NoPadding";
    private static final SecureRandom SECURE_RANDOM = new SecureRandom();

    public byte[] encrypt(byte[] plaintext, MachineKeyStore keyStore) {
        if (plaintext == null) {
            throw new StorageCryptoException("Plaintext must not be null");
        }
        if (keyStore == null) {
            throw new StorageCryptoException("KeyStore must not be null");
        }

        byte[] salt = new byte[SALT_LENGTH];
        byte[] iv = new byte[IV_LENGTH];
        SECURE_RANDOM.nextBytes(salt);
        SECURE_RANDOM.nextBytes(iv);

        byte[] header = new byte[HEADER_LENGTH];
        System.arraycopy(MAGIC, 0, header, 0, MAGIC.length);
        header[MAGIC.length] = VERSION;
        System.arraycopy(salt, 0, header, MAGIC.length + 1, SALT_LENGTH);
        System.arraycopy(iv, 0, header, MAGIC.length + 1 + SALT_LENGTH, IV_LENGTH);

        try {
            SecretKey key = keyStore.resolveKey(salt);
            Cipher cipher = Cipher.getInstance(TRANSFORMATION);
            cipher.init(Cipher.ENCRYPT_MODE, key, new GCMParameterSpec(TAG_LENGTH_BITS, iv));
            cipher.updateAAD(header);
            byte[] ciphertext = cipher.doFinal(plaintext);

            byte[] envelope = new byte[HEADER_LENGTH + ciphertext.length];
            System.arraycopy(header, 0, envelope, 0, HEADER_LENGTH);
            System.arraycopy(ciphertext, 0, envelope, HEADER_LENGTH, ciphertext.length);
            return envelope;
        } catch (GeneralSecurityException e) {
            throw new StorageCryptoException("Failed to encrypt payload", e);
        }
    }

    public byte[] decrypt(byte[] envelope, MachineKeyStore keyStore) {
        if (envelope == null) {
            throw new StorageCryptoException("Encrypted envelope must not be null");
        }
        if (keyStore == null) {
            throw new StorageCryptoException("KeyStore must not be null");
        }
        if (envelope.length < MIN_ENVELOPE_LENGTH) {
            throw new StorageCryptoException("Invalid encrypted envelope: truncated header or payload");
        }
        if (!Arrays.equals(envelope, 0, MAGIC.length, MAGIC, 0, MAGIC.length)) {
            throw new StorageCryptoException("Invalid encrypted envelope: bad magic header");
        }
        if (envelope[MAGIC.length] != VERSION) {
            throw new StorageCryptoException("Unsupported encrypted envelope version: " + envelope[MAGIC.length]);
        }

        int saltOffset = MAGIC.length + 1;
        int ivOffset = saltOffset + SALT_LENGTH;
        byte[] salt = Arrays.copyOfRange(envelope, saltOffset, ivOffset);
        byte[] iv = Arrays.copyOfRange(envelope, ivOffset, HEADER_LENGTH);

        try {
            SecretKey key = keyStore.resolveKey(salt);
            Cipher cipher = Cipher.getInstance(TRANSFORMATION);
            cipher.init(Cipher.DECRYPT_MODE, key, new GCMParameterSpec(TAG_LENGTH_BITS, iv));
            cipher.updateAAD(envelope, 0, HEADER_LENGTH);
            return cipher.doFinal(envelope, HEADER_LENGTH, envelope.length - HEADER_LENGTH);
        } catch (GeneralSecurityException e) {
            throw new StorageCryptoException("Failed to decrypt payload", e);
        }
    }
}
