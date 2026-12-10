package market.storage.crypto;

import market.storage.StorageCryptoException;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import javax.crypto.SecretKey;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Arrays;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class AesGcmCipherTest {

    @TempDir
    Path tempDir;

    @Test
    @DisplayName("Round-trip encryption produces TMM1 envelope without plaintext bytes and decrypts cleanly")
    void roundTripEncryptDecrypt() {
        MachineKeyStore keyStore = new MachineKeyStore(tempDir.resolve(".master.key"), "correct-horse-battery-staple");
        AesGcmCipher cipher = new AesGcmCipher();
        byte[] plaintext = "{\"lots\":[{\"symbol\":\"TCS.NS\",\"buyPrice\":4100.25}]}"
            .getBytes(StandardCharsets.UTF_8);

        byte[] envelope = cipher.encrypt(plaintext, keyStore);

        assertThat(keyStore.isPassphraseMode()).isTrue();
        assertThat(envelope.length).isGreaterThanOrEqualTo(4 + 1 + 16 + 12 + plaintext.length + 16);
        assertThat(Arrays.copyOfRange(envelope, 0, 4))
            .isEqualTo("TMM1".getBytes(StandardCharsets.US_ASCII));
        assertThat(envelope[4]).isEqualTo((byte) 1);
        assertThat(containsSubarray(envelope, plaintext)).isFalse();

        byte[] decrypted = cipher.decrypt(envelope, keyStore);
        assertThat(decrypted).isEqualTo(plaintext);
    }

    @Test
    @DisplayName("Decrypting tampered ciphertext or using wrong passphrase throws StorageCryptoException")
    void wrongKeyOrTamperThrows() {
        MachineKeyStore writerStore = new MachineKeyStore(tempDir.resolve(".master.key"), "alpha-passphrase");
        MachineKeyStore wrongStore = new MachineKeyStore(tempDir.resolve(".master.key"), "omega-passphrase");
        AesGcmCipher cipher = new AesGcmCipher();
        byte[] plaintext = "sensitive-portfolio-data".getBytes(StandardCharsets.UTF_8);

        byte[] envelope = cipher.encrypt(plaintext, writerStore);

        assertThatThrownBy(() -> cipher.decrypt(envelope, wrongStore))
            .isInstanceOf(StorageCryptoException.class);

        byte[] tampered = Arrays.copyOf(envelope, envelope.length);
        tampered[tampered.length - 1] ^= 0x01;
        assertThatThrownBy(() -> cipher.decrypt(tampered, writerStore))
            .isInstanceOf(StorageCryptoException.class);

        byte[] badMagic = Arrays.copyOf(envelope, envelope.length);
        badMagic[0] = 'X';
        assertThatThrownBy(() -> cipher.decrypt(badMagic, writerStore))
            .isInstanceOf(StorageCryptoException.class);

        assertThatThrownBy(() -> cipher.decrypt(new byte[] { 'T', 'M', 'M', '1' }, writerStore))
            .isInstanceOf(StorageCryptoException.class);
    }

    @Test
    @DisplayName("MachineKeyStore auto-generates and reloads persistent 256-bit key file")
    void machineKeyStorePersistsKey() {
        Path keyFile = tempDir.resolve("nested").resolve(".master.key");
        MachineKeyStore firstStore = new MachineKeyStore(keyFile, null);
        byte[] salt = new byte[16];

        SecretKey firstKey = firstStore.resolveKey(salt);

        assertThat(firstStore.isPassphraseMode()).isFalse();
        assertThat(Files.exists(keyFile)).isTrue();
        assertThat(firstKey.getAlgorithm()).isEqualTo("AES");
        assertThat(firstKey.getEncoded()).hasSize(32);

        MachineKeyStore reloadedStore = new MachineKeyStore(keyFile, null);
        SecretKey reloadedKey = reloadedStore.resolveKey(salt);

        assertThat(reloadedKey.getEncoded()).isEqualTo(firstKey.getEncoded());

        AesGcmCipher cipher = new AesGcmCipher();
        byte[] payload = "machine-key-protected-payload".getBytes(StandardCharsets.UTF_8);
        byte[] envelope = cipher.encrypt(payload, firstStore);
        assertThat(cipher.decrypt(envelope, reloadedStore)).isEqualTo(payload);
    }

    @Test
    @DisplayName("Empty plaintext round-trips and repeated encryptions use unique salt and IV")
    void emptyPlaintextAndUniqueEnvelopes() {
        MachineKeyStore keyStore = new MachineKeyStore(tempDir.resolve(".master.key"), "unique-iv-pass");
        AesGcmCipher cipher = new AesGcmCipher();

        byte[] emptyEnvelope = cipher.encrypt(new byte[0], keyStore);
        assertThat(emptyEnvelope).hasSize(4 + 1 + 16 + 12 + 16);
        assertThat(cipher.decrypt(emptyEnvelope, keyStore)).isEmpty();

        byte[] payload = "same-input".getBytes(StandardCharsets.UTF_8);
        byte[] first = cipher.encrypt(payload, keyStore);
        byte[] second = cipher.encrypt(payload, keyStore);
        assertThat(first).isNotEqualTo(second);
        assertThat(cipher.decrypt(first, keyStore)).isEqualTo(payload);
        assertThat(cipher.decrypt(second, keyStore)).isEqualTo(payload);
    }

    @Test
    @DisplayName("System property market.storage.key activates passphrase mode and invalid key files fail")
    void systemPropertyPassphraseAndInvalidKeyFile() throws Exception {
        String previous = System.getProperty(MachineKeyStore.PROP_STORAGE_KEY);
        Path unusedKeyFile = tempDir.resolve("unused.key");
        try {
            System.setProperty(MachineKeyStore.PROP_STORAGE_KEY, "prop-secret-key");
            MachineKeyStore propStore = new MachineKeyStore(unusedKeyFile, null);
            assertThat(propStore.isPassphraseMode()).isTrue();

            AesGcmCipher cipher = new AesGcmCipher();
            byte[] payload = "prop-protected".getBytes(StandardCharsets.UTF_8);
            byte[] envelope = cipher.encrypt(payload, propStore);
            assertThat(Files.exists(unusedKeyFile)).isFalse();
            assertThat(cipher.decrypt(envelope, new MachineKeyStore(unusedKeyFile, "prop-secret-key")))
                .isEqualTo(payload);
        } finally {
            if (previous == null) {
                System.clearProperty(MachineKeyStore.PROP_STORAGE_KEY);
            } else {
                System.setProperty(MachineKeyStore.PROP_STORAGE_KEY, previous);
            }
        }

        Path badKeyFile = tempDir.resolve("bad.key");
        Files.write(badKeyFile, new byte[16]);
        MachineKeyStore badStore = new MachineKeyStore(badKeyFile, null);
        assertThatThrownBy(() -> badStore.resolveKey(new byte[16]))
            .isInstanceOf(StorageCryptoException.class);
    }

    private static boolean containsSubarray(byte[] haystack, byte[] needle) {
        if (needle.length == 0 || needle.length > haystack.length) {
            return false;
        }
        outer:
        for (int i = 0; i <= haystack.length - needle.length; i++) {
            for (int j = 0; j < needle.length; j++) {
                if (haystack[i + j] != needle[j]) {
                    continue outer;
                }
            }
            return true;
        }
        return false;
    }
}
