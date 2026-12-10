package market.storage;

import market.portfolio.HoldingLot;
import market.portfolio.PortfolioJsonCodec;
import market.storage.crypto.MachineKeyStore;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Arrays;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class EncryptedFileStorageBackendTest {

    @TempDir
    Path tempDir;

    private MachineKeyStore newKeyStore() {
        return new MachineKeyStore(tempDir.resolve(".master.key"), "test-storage-passphrase");
    }

    @Test
    @DisplayName("Written store file is TMM1 encrypted binary without plaintext symbols or JSON braces")
    void writtenFileIsEncryptedBinaryWithoutPlaintext() throws Exception {
        Path storePath = tempDir.resolve("market-store.enc");
        MachineKeyStore keyStore = newKeyStore();

        try (EncryptedFileStorageBackend backend = new EncryptedFileStorageBackend(storePath, null, keyStore)) {
            assertThat(backend.mode()).isEqualTo(StorageMode.LOCAL_ENCRYPTED);
            backend.addWatchlistSymbol("RELIANCE.NS");
            backend.upsertLot(new HoldingLot(
                "lot-1",
                "TCS.NS",
                5.5,
                4100.25,
                "2026-10-01",
                "Core holding",
                1000L,
                2000L
            ));
        }

        assertThat(Files.exists(storePath)).isTrue();
        byte[] raw = Files.readAllBytes(storePath);
        assertThat(raw.length).isGreaterThan(32);
        assertThat(Arrays.copyOfRange(raw, 0, 4))
            .isEqualTo("TMM1".getBytes(StandardCharsets.US_ASCII));
        assertThat(containsAscii(raw, "RELIANCE.NS")).isFalse();
        assertThat(containsAscii(raw, "TCS.NS")).isFalse();
        assertThat(containsAscii(raw, "Core holding")).isFalse();
        assertThat(containsAscii(raw, "\"watchlist\"")).isFalse();
        assertThat(containsAscii(raw, "{\"")).isFalse();
    }

    @Test
    @DisplayName("Watchlist order and lot CRUD survive close and reopen")
    void watchlistAndLotsSurviveCloseAndReopen() {
        Path storePath = tempDir.resolve("market-store.enc");
        MachineKeyStore keyStore = newKeyStore();

        HoldingLot lot1 = new HoldingLot("lot-1", "AAPL", 2.0, 210.5, "2026-09-15", "US tech", 100L, 100L);
        HoldingLot lot2 = new HoldingLot("lot-2", "INFY.NS", 10.12345, 1650.75, "2026-10-05", "IT", 200L, 200L);
        HoldingLot updatedLot1 = new HoldingLot("lot-1", "AAPL", 3.0, 215.0, "2026-09-15", "Topped up", 100L, 300L);

        try (EncryptedFileStorageBackend backend = new EncryptedFileStorageBackend(storePath, null, keyStore)) {
            backend.addWatchlistSymbol("tcs.ns");
            backend.addWatchlistSymbol("AAPL");
            backend.addWatchlistSymbol("INFY.NS");
            backend.addWatchlistSymbol("AAPL"); // duplicate ignored
            backend.removeWatchlistSymbol("aapl");
            backend.addWatchlistSymbol("MSFT");

            backend.upsertLot(lot1);
            backend.upsertLot(lot2);
            backend.upsertLot(updatedLot1);
            assertThat(backend.deleteLot("lot-2")).isTrue();
            assertThat(backend.deleteLot("missing-lot")).isFalse();
        }

        try (EncryptedFileStorageBackend reopened = new EncryptedFileStorageBackend(storePath, null, keyStore)) {
            assertThat(reopened.loadWatchlist()).containsExactly("TCS.NS", "INFY.NS", "MSFT");
            assertThat(reopened.loadLots()).containsExactly(updatedLot1);
        }
    }

    @Test
    @DisplayName("Auto-imports legacy portfolio.json on first boot when encrypted store is absent")
    void autoImportsLegacyPortfolioJsonOnFirstBoot() throws Exception {
        Path storePath = tempDir.resolve("market-store.enc");
        Path legacyPath = tempDir.resolve("portfolio.json");
        MachineKeyStore keyStore = newKeyStore();

        HoldingLot legacyLot = new HoldingLot(
            "legacy-1",
            "HDFCBANK.NS",
            4.0,
            1620.0,
            "2026-08-01",
            "Legacy lot",
            500L,
            600L
        );
        Files.writeString(legacyPath, PortfolioJsonCodec.serialize(List.of(legacyLot)), StandardCharsets.UTF_8);

        try (EncryptedFileStorageBackend backend = new EncryptedFileStorageBackend(storePath, legacyPath, keyStore)) {
            assertThat(backend.loadWatchlist()).isEmpty();
            assertThat(backend.loadLots()).containsExactly(legacyLot);
        }

        assertThat(Files.exists(storePath)).isTrue();
        byte[] raw = Files.readAllBytes(storePath);
        assertThat(Arrays.copyOfRange(raw, 0, 4))
            .isEqualTo("TMM1".getBytes(StandardCharsets.US_ASCII));

        // Subsequent boot reads the encrypted store even if legacy file is removed
        Files.deleteIfExists(legacyPath);
        try (EncryptedFileStorageBackend reopened = new EncryptedFileStorageBackend(storePath, legacyPath, keyStore)) {
            assertThat(reopened.loadLots()).containsExactly(legacyLot);
        }
    }

    @Test
    @DisplayName("replaceAll atomically replaces both watchlist and lots and persists across reopen")
    void replaceAllReplacesWatchlistAndLots() {
        Path storePath = tempDir.resolve("market-store.enc");
        MachineKeyStore keyStore = newKeyStore();

        HoldingLot oldLot = new HoldingLot("old-1", "IBM", 1.0, 150.0, "2026-01-01", "", 10L, 10L);
        HoldingLot newLotA = new HoldingLot("new-1", "NVDA", 4.0, 120.25, "2026-11-01", "AI", 20L, 20L);
        HoldingLot newLotB = new HoldingLot("new-2", "TCS.NS", 2.5, 4050.0, "2026-11-02", "India", 30L, 30L);

        try (EncryptedFileStorageBackend backend = new EncryptedFileStorageBackend(storePath, null, keyStore)) {
            backend.saveWatchlist(List.of("IBM", "ORCL"));
            backend.upsertLot(oldLot);

            backend.replaceAll(List.of(" nvda ", "TCS.NS", "NVDA"), List.of(newLotA, newLotB));

            assertThat(backend.loadWatchlist()).containsExactly("NVDA", "TCS.NS");
            assertThat(backend.loadLots()).containsExactly(newLotA, newLotB);
        }

        try (EncryptedFileStorageBackend reopened = new EncryptedFileStorageBackend(storePath, null, keyStore)) {
            assertThat(reopened.loadWatchlist()).containsExactly("NVDA", "TCS.NS");
            assertThat(reopened.loadLots()).containsExactly(newLotA, newLotB);
        }
    }

    @Test
    @DisplayName("testConnection validates keyStore and storePath parent directory")
    void testConnectionValidatesEnvironment() throws Exception {
        Path storePath = tempDir.resolve("nested").resolve("market-store.enc");
        MachineKeyStore keyStore = newKeyStore();

        try (EncryptedFileStorageBackend backend = new EncryptedFileStorageBackend(storePath, null, keyStore)) {
            backend.testConnection();
            assertThat(Files.isDirectory(storePath.getParent())).isTrue();
        }

        Path fileBlockingDir = tempDir.resolve("not-a-dir");
        Files.writeString(fileBlockingDir, "blocking-file", StandardCharsets.UTF_8);
        Path invalidStorePath = fileBlockingDir.resolve("market-store.enc");
        try (EncryptedFileStorageBackend badBackend = new EncryptedFileStorageBackend(invalidStorePath, null, keyStore)) {
            assertThatThrownBy(badBackend::testConnection)
                .isInstanceOf(StorageCryptoException.class);
        }
    }

    @Test
    @DisplayName("Wrong passphrase fails decryption and invalid inputs are rejected at the boundary")
    void wrongPassphraseAndInvalidInputsRejected() {
        Path storePath = tempDir.resolve("market-store.enc");
        MachineKeyStore writerStore = new MachineKeyStore(tempDir.resolve(".master.key"), "alpha-secret");
        MachineKeyStore wrongStore = new MachineKeyStore(tempDir.resolve(".master.key"), "wrong-secret");

        try (EncryptedFileStorageBackend backend = new EncryptedFileStorageBackend(storePath, null, writerStore)) {
            backend.addWatchlistSymbol("TCS.NS");
            assertThatThrownBy(() -> backend.addWatchlistSymbol("   "))
                .isInstanceOf(IllegalArgumentException.class);
            assertThatThrownBy(() -> backend.removeWatchlistSymbol(null))
                .isInstanceOf(IllegalArgumentException.class);
            assertThatThrownBy(() -> backend.upsertLot(
                new HoldingLot("bad-qty", "TCS.NS", 0.0, 100.0, "2026-10-01", "", 1L, 1L)
            )).isInstanceOf(IllegalArgumentException.class);
        }

        assertThatThrownBy(() -> new EncryptedFileStorageBackend(storePath, null, wrongStore))
            .isInstanceOf(StorageCryptoException.class);
    }

    @Test
    @DisplayName("MarketStoreJsonCodec roundtrips escaped strings and recovers from corrupt JSON")
    void codecRoundtripAndCorruptJsonRecovery() {
        HoldingLot lot = new HoldingLot(
            "lot-esc",
            "RELIANCE.NS",
            1.12346,
            2950.5,
            "2026-10-01",
            "Line 1\n\"Core\"",
            100L,
            200L
        );
        String json = MarketStoreJsonCodec.serialize(List.of("aapl", "RELIANCE.NS", "AAPL"), List.of(lot));
        MarketStoreJsonCodec.StoreSnapshot snapshot = MarketStoreJsonCodec.deserialize(json);

        assertThat(snapshot.watchlist()).containsExactly("AAPL", "RELIANCE.NS");
        assertThat(snapshot.lots()).containsExactly(lot);
        assertThat(MarketStoreJsonCodec.deserialize("not-valid-json{")).isEqualTo(
            new MarketStoreJsonCodec.StoreSnapshot(List.of(), List.of())
        );
    }

    private static boolean containsAscii(byte[] haystack, String needle) {
        byte[] needleBytes = needle.getBytes(StandardCharsets.UTF_8);
        if (needleBytes.length == 0 || needleBytes.length > haystack.length) {
            return false;
        }
        outer:
        for (int i = 0; i <= haystack.length - needleBytes.length; i++) {
            for (int j = 0; j < needleBytes.length; j++) {
                if (haystack[i + j] != needleBytes[j]) {
                    continue outer;
                }
            }
            return true;
        }
        return false;
    }
}
