package market.web;

import market.alert.AlertController;
import market.alert.AlertRepository;
import market.alert.AlertRuleEngine;
import market.bus.aeron.AeronTelemetryCollector;
import market.portfolio.PortfolioController;
import market.portfolio.PortfolioRepository;
import market.provider.yahoo.YahooFinanceProvider;
import market.storage.MarketStorageBackend;
import market.storage.PostgresCredentials;
import market.storage.StorageController;
import market.storage.StorageManager;
import market.storage.StorageMode;
import market.storage.crypto.MachineKeyStore;
import market.sbe.MarketTickEncoder;
import market.sbe.MessageHeaderEncoder;
import market.sbe.ModelProvider;
import org.agrona.concurrent.UnsafeBuffer;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.io.BufferedReader;
import java.io.InputStreamReader;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;

class MarketHttpServerTest {

    private MarketHttpServer server;
    private YahooFinanceProvider provider;
    private MarketStreamBroadcaster broadcaster;
    private DynamicWatchlistController controller;
    private AlertRepository alertRepository;
    private AlertRuleEngine alertEngine;
    private AlertController alertController;
    private PortfolioRepository portfolioRepository;
    private PortfolioController portfolioController;
    private HttpClient client;

    @BeforeEach
    void setUp() throws Exception {
        provider = new YahooFinanceProvider();
        provider.subscribe(List.of("RELIANCE.NS", "TCS.NS"));
        broadcaster = new MarketStreamBroadcaster();
        controller = new DynamicWatchlistController(provider);

        java.nio.file.Path tempAlertsPath = java.nio.file.Files.createTempFile("alerts-test-", ".json");
        alertRepository = new AlertRepository(tempAlertsPath, provider);
        alertEngine = new AlertRuleEngine(alertRepository);
        alertController = new AlertController(alertRepository, alertEngine, null, provider);

        java.nio.file.Path tempPortfolioPath = java.nio.file.Files.createTempFile("portfolio-test-", ".json");
        portfolioRepository = new PortfolioRepository(tempPortfolioPath, provider);
        portfolioController = new PortfolioController(portfolioRepository);

        server = new MarketHttpServer(
            "127.0.0.1",
            0,
            "/market",
            broadcaster,
            controller,
            new AeronTelemetryCollector(),
            alertController,
            portfolioController
        );
        server.start();

        client = HttpClient.newBuilder()
            .connectTimeout(Duration.ofSeconds(3))
            .build();
    }

    @AfterEach
    void tearDown() {
        if (server != null) {
            server.stop();
        }
        if (alertRepository != null) {
            alertRepository.close();
        }
        if (portfolioRepository != null) {
            portfolioRepository.close();
        }
    }

    @Test
    @DisplayName("Should expose correct port and normalized context path")
    void shouldExposePortAndContextPath() {
        assertThat(server.getPort()).isGreaterThan(0);
        assertThat(server.getContextPath()).isEqualTo("/market");
    }

    @Test
    @DisplayName("Should serve static HTML on root and index.html under context path")
    void shouldServeStaticHtml() throws Exception {
        HttpRequest rootReq = HttpRequest.newBuilder()
            .uri(URI.create("http://127.0.0.1:" + server.getPort() + "/market/"))
            .GET()
            .build();
        HttpResponse<String> rootResp = client.send(rootReq, HttpResponse.BodyHandlers.ofString());
        assertThat(rootResp.statusCode()).isEqualTo(200);
        assertThat(rootResp.headers().firstValue("Content-Type")).hasValueSatisfying(ct -> assertThat(ct).contains("text/html"));
        assertThat(rootResp.body()).containsIgnoringCase("Track My Market");
        assertThat(rootResp.body()).contains("btn-portfolio-page");
        assertThat(rootResp.body()).contains("href=\"./portfolio\"");
        assertThat(rootResp.body()).contains("header-portfolio-pnl");
        assertThat(rootResp.body()).contains("./api/portfolio");
        assertThat(rootResp.body()).contains("storageStatusBtn");
        assertThat(rootResp.body()).contains("storageModal");
        assertThat(rootResp.body()).doesNotContain("portfolio-drawer");

        HttpRequest indexReq = HttpRequest.newBuilder()
            .uri(URI.create("http://127.0.0.1:" + server.getPort() + "/market/index.html"))
            .GET()
            .build();
        HttpResponse<String> indexResp = client.send(indexReq, HttpResponse.BodyHandlers.ofString());
        assertThat(indexResp.statusCode()).isEqualTo(200);
        assertThat(indexResp.body()).containsIgnoringCase("Track My Market");
    }

    @Test
    @DisplayName("Should serve GET, POST, DELETE symbols API under context path")
    void shouldHandleSymbolsApi() throws Exception {
        // GET symbols
        HttpRequest getReq = HttpRequest.newBuilder()
            .uri(URI.create("http://127.0.0.1:" + server.getPort() + "/market/api/symbols"))
            .GET()
            .build();
        HttpResponse<String> getResp = client.send(getReq, HttpResponse.BodyHandlers.ofString());
        assertThat(getResp.statusCode()).isEqualTo(200);
        assertThat(getResp.headers().firstValue("Content-Type")).hasValueSatisfying(ct -> assertThat(ct).contains("application/json"));
        assertThat(getResp.body()).contains("RELIANCE.NS", "TCS.NS");

        // POST symbol
        HttpRequest postReq = HttpRequest.newBuilder()
            .uri(URI.create("http://127.0.0.1:" + server.getPort() + "/market/api/symbols"))
            .header("Content-Type", "application/json")
            .POST(HttpRequest.BodyPublishers.ofString("{\"symbol\":\"INFY.NS\"}"))
            .build();
        HttpResponse<String> postResp = client.send(postReq, HttpResponse.BodyHandlers.ofString());
        assertThat(postResp.statusCode()).isEqualTo(200);
        assertThat(postResp.body()).contains("INFY.NS");

        // DELETE symbol
        HttpRequest deleteReq = HttpRequest.newBuilder()
            .uri(URI.create("http://127.0.0.1:" + server.getPort() + "/market/api/symbols/TCS.NS"))
            .DELETE()
            .build();
        HttpResponse<String> deleteResp = client.send(deleteReq, HttpResponse.BodyHandlers.ofString());
        assertThat(deleteResp.statusCode()).isEqualTo(200);
        assertThat(deleteResp.body()).doesNotContain("TCS.NS");
        assertThat(deleteResp.body()).contains("INFY.NS");
    }

    @Test
    @DisplayName("Should return 400 when POST /api/symbols receives invalid payload")
    void shouldReturn400OnInvalidSymbolPayload() throws Exception {
        HttpRequest badReq = HttpRequest.newBuilder()
            .uri(URI.create("http://127.0.0.1:" + server.getPort() + "/market/api/symbols"))
            .header("Content-Type", "application/json")
            .POST(HttpRequest.BodyPublishers.ofString("{\"invalid\":\"key\"}"))
            .build();
        HttpResponse<String> badResp = client.send(badReq, HttpResponse.BodyHandlers.ofString());
        assertThat(badResp.statusCode()).isEqualTo(400);
    }

    @Test
    @DisplayName("Should establish SSE stream with initial snapshot and streaming ticks")
    void shouldEstablishSseStreamAndReceiveInitialSnapshotAndTicks() throws Exception {
        // Pre-populate broadcaster with a quote
        UnsafeBuffer buffer = new UnsafeBuffer(ByteBuffer.allocateDirect(256));
        new MarketTickEncoder().wrapAndApplyHeader(buffer, 0, new MessageHeaderEncoder())
            .price(25005000L)
            .quoteTimestampNs(1730790000000000000L)
            .ingressTimestampNs(System.currentTimeMillis() * 1_000_000L)
            .fetchDurationNs(10_000_000L)
            .provider(ModelProvider.YAHOO)
            .symbol().value("RELIANCE.NS");
        broadcaster.onFragment(buffer, 0, 256, null);

        HttpRequest streamReq = HttpRequest.newBuilder()
            .uri(URI.create("http://127.0.0.1:" + server.getPort() + "/market/api/stream"))
            .GET()
            .build();

        HttpResponse<java.io.InputStream> streamResp = client.send(streamReq, HttpResponse.BodyHandlers.ofInputStream());
        assertThat(streamResp.statusCode()).isEqualTo(200);
        assertThat(streamResp.headers().firstValue("Content-Type")).hasValueSatisfying(ct -> assertThat(ct).contains("text/event-stream"));
        assertThat(streamResp.headers().firstValue("Cache-Control")).hasValueSatisfying(cc -> assertThat(cc).contains("no-cache"));
        assertThat(streamResp.headers().firstValue("X-Accel-Buffering")).hasValue("no");

        BufferedReader reader = new BufferedReader(new InputStreamReader(streamResp.body(), StandardCharsets.UTF_8));
        String line1 = reader.readLine();
        String line2 = reader.readLine();
        reader.readLine(); // empty line

        assertThat(line1).isEqualTo("event: initial-snapshot");
        assertThat(line2).contains("data: ").contains("RELIANCE.NS").contains("2500.5");

        // Now broadcast a live tick
        new MarketTickEncoder().wrapAndApplyHeader(buffer, 0, new MessageHeaderEncoder())
            .price(35000000L)
            .quoteTimestampNs(1730790000000000000L)
            .ingressTimestampNs(System.currentTimeMillis() * 1_000_000L)
            .fetchDurationNs(12_000_000L)
            .provider(ModelProvider.YAHOO)
            .symbol().value("TCS.NS");
        broadcaster.onFragment(buffer, 0, 256, null);

        String tickEvent = reader.readLine();
        String tickData = reader.readLine();
        reader.readLine(); // empty line

        assertThat(tickEvent).isEqualTo("event: tick");
        assertThat(tickData).contains("data: ").contains("TCS.NS").contains("3500.0");

        streamResp.body().close();
    }

    @Test
    @DisplayName("Should return 404 for unknown paths under context")
    void shouldReturn404ForUnknownPaths() throws Exception {
        HttpRequest req = HttpRequest.newBuilder()
            .uri(URI.create("http://127.0.0.1:" + server.getPort() + "/market/unknown/path"))
            .GET()
            .build();
        HttpResponse<String> resp = client.send(req, HttpResponse.BodyHandlers.ofString());
        assertThat(resp.statusCode()).isEqualTo(404);
    }

    @Test
    @DisplayName("Should return 405 for unsupported HTTP methods on endpoints")
    void shouldReturn405ForUnsupportedMethods() throws Exception {
        // POST to /api/stream
        HttpRequest postStreamReq = HttpRequest.newBuilder()
            .uri(URI.create("http://127.0.0.1:" + server.getPort() + "/market/api/stream"))
            .POST(HttpRequest.BodyPublishers.noBody())
            .build();
        HttpResponse<Void> postStreamResp = client.send(postStreamReq, HttpResponse.BodyHandlers.discarding());
        assertThat(postStreamResp.statusCode()).isEqualTo(405);

        // PUT to /api/symbols
        HttpRequest putSymbolsReq = HttpRequest.newBuilder()
            .uri(URI.create("http://127.0.0.1:" + server.getPort() + "/market/api/symbols"))
            .PUT(HttpRequest.BodyPublishers.noBody())
            .build();
        HttpResponse<Void> putSymbolsResp = client.send(putSymbolsReq, HttpResponse.BodyHandlers.discarding());
        assertThat(putSymbolsResp.statusCode()).isEqualTo(405);
    }

    @Test
    @DisplayName("Should return 400 when DELETE /api/symbols has invalid or missing symbol")
    void shouldReturn400OnInvalidDeleteSymbol() throws Exception {
        // DELETE /api/symbols with empty symbol
        HttpRequest deleteEmptyReq = HttpRequest.newBuilder()
            .uri(URI.create("http://127.0.0.1:" + server.getPort() + "/market/api/symbols/"))
            .DELETE()
            .build();
        HttpResponse<String> deleteEmptyResp = client.send(deleteEmptyReq, HttpResponse.BodyHandlers.ofString());
        assertThat(deleteEmptyResp.statusCode()).isEqualTo(400);

        // DELETE with invalid symbol format
        HttpRequest deleteInvalidReq = HttpRequest.newBuilder()
            .uri(URI.create("http://127.0.0.1:" + server.getPort() + "/market/api/symbols/INVALID$$$SYMBOL"))
            .DELETE()
            .build();
        HttpResponse<String> deleteInvalidResp = client.send(deleteInvalidReq, HttpResponse.BodyHandlers.ofString());
        assertThat(deleteInvalidResp.statusCode()).isEqualTo(400);
    }

    @Test
    @DisplayName("Should normalize context paths properly (e.g. root, trailing slashes)")
    void shouldNormalizeContextPaths() throws Exception {
        MarketHttpServer rootServer = new MarketHttpServer("127.0.0.1", 0, "/", broadcaster, controller);
        rootServer.start();
        try {
            assertThat(rootServer.getContextPath()).isEqualTo("/");
            HttpRequest req = HttpRequest.newBuilder()
                .uri(URI.create("http://127.0.0.1:" + rootServer.getPort() + "/api/symbols"))
                .GET()
                .build();
            HttpResponse<String> resp = client.send(req, HttpResponse.BodyHandlers.ofString());
            assertThat(resp.statusCode()).isEqualTo(200);
            assertThat(resp.body()).contains("RELIANCE.NS");
        } finally {
            rootServer.stop();
        }

        MarketHttpServer slashServer = new MarketHttpServer("127.0.0.1", 0, "/market/", broadcaster, controller);
        slashServer.start();
        try {
            assertThat(slashServer.getContextPath()).isEqualTo("/market");
            HttpRequest req = HttpRequest.newBuilder()
                .uri(URI.create("http://127.0.0.1:" + slashServer.getPort() + "/market/api/symbols"))
                .GET()
                .build();
            HttpResponse<String> resp = client.send(req, HttpResponse.BodyHandlers.ofString());
            assertThat(resp.statusCode()).isEqualTo(200);
            assertThat(resp.body()).contains("RELIANCE.NS");
        } finally {
            slashServer.stop();
        }
    }

    @Test
    @DisplayName("Should serve symbols status API under context path")
    void shouldServeSymbolsStatusEndpoint() throws Exception {
        HttpRequest req = HttpRequest.newBuilder()
            .uri(URI.create("http://127.0.0.1:" + server.getPort() + "/market/api/symbols/status"))
            .GET()
            .build();
        HttpResponse<String> resp = client.send(req, HttpResponse.BodyHandlers.ofString());
        assertThat(resp.statusCode()).isEqualTo(200);
        assertThat(resp.headers().firstValue("Content-Type").orElse("")).contains("application/json");
        assertThat(resp.body()).contains("RELIANCE.NS");
    }

    @Test
    @DisplayName("Should serve search API under context path")
    void shouldServeSearchEndpoint() throws Exception {
        HttpRequest req = HttpRequest.newBuilder()
            .uri(URI.create("http://127.0.0.1:" + server.getPort() + "/market/api/search?q=test"))
            .GET()
            .build();
        HttpResponse<String> resp = client.send(req, HttpResponse.BodyHandlers.ofString());
        assertThat(resp.statusCode()).isEqualTo(200);
        assertThat(resp.headers().firstValue("Content-Type").orElse("")).contains("application/json");
        assertThat(resp.body()).startsWith("[").endsWith("]");
    }

    @Test
    @DisplayName("Should serve chart API under context path")
    void shouldServeChartEndpoint() throws Exception {
        HttpRequest req = HttpRequest.newBuilder()
            .uri(URI.create("http://127.0.0.1:" + server.getPort() + "/market/api/chart?symbol=RELIANCE.NS&timeframe=1d"))
            .GET()
            .build();
        HttpResponse<String> resp = client.send(req, HttpResponse.BodyHandlers.ofString());
        assertThat(resp.statusCode()).isEqualTo(200);
        assertThat(resp.headers().firstValue("Content-Type").orElse("")).contains("application/json");
        assertThat(resp.body()).contains("\"symbol\":\"RELIANCE.NS\"");
        assertThat(resp.body()).contains("\"timeframe\":\"1d\"");
    }

    @Test
    @DisplayName("Should serve FX rates API under context path")
    void shouldServeFxEndpoint() throws Exception {
        HttpRequest req = HttpRequest.newBuilder()
            .uri(URI.create("http://127.0.0.1:" + server.getPort() + "/market/api/fx"))
            .GET()
            .build();
        HttpResponse<String> resp = client.send(req, HttpResponse.BodyHandlers.ofString());
        assertThat(resp.statusCode()).isEqualTo(200);
        assertThat(resp.headers().firstValue("Content-Type").orElse("")).contains("application/json");
        assertThat(resp.body()).contains("\"base\":\"USD\"");
        assertThat(resp.body()).contains("\"rates\":");
        assertThat(resp.body()).contains("\"INR\":");
        assertThat(resp.body()).contains("\"BRL\":");
        assertThat(resp.body()).contains("\"CNY\":");
    }

    @Test
    @DisplayName("Should serve Aeron telemetry stats API under context path")
    void shouldServeAeronStatsEndpoint() throws Exception {
        HttpRequest req = HttpRequest.newBuilder()
            .uri(URI.create("http://127.0.0.1:" + server.getPort() + "/market/api/aeron/stats"))
            .GET()
            .build();
        HttpResponse<String> resp = client.send(req, HttpResponse.BodyHandlers.ofString());
        assertThat(resp.statusCode()).isEqualTo(200);
        assertThat(resp.headers().firstValue("Content-Type").orElse("")).contains("application/json");
        assertThat(resp.body()).contains("\"channel\": \"aeron:ipc\"");
        assertThat(resp.body()).contains("\"streamId\": 1001");
        assertThat(resp.body()).contains("\"mediaDriver\": \"ArchivingMediaDriver Embedded IPC\"");
        assertThat(resp.body()).contains("\"status\": \"HEALTHY\"");
        assertThat(resp.body()).contains("\"lagBytes\":");
        assertThat(resp.body()).contains("\"latencyUs\":");
        assertThat(resp.body()).contains("\"backpressureEvents\":");
        assertThat(resp.body()).contains("\"offHeapAllocation\": \"Zero (DirectBuffer)\"");

        // Should reject POST with 405
        HttpRequest postReq = HttpRequest.newBuilder()
            .uri(URI.create("http://127.0.0.1:" + server.getPort() + "/market/api/aeron/stats"))
            .POST(HttpRequest.BodyPublishers.noBody())
            .build();
        HttpResponse<String> postResp = client.send(postReq, HttpResponse.BodyHandlers.ofString());
        assertThat(postResp.statusCode()).isEqualTo(405);
    }

    @Test
    @DisplayName("Should serve Alert CRUD, toggle, and Telegram configuration endpoints under context path")
    void shouldServeAlertEndpoints() throws Exception {
        // 1. GET /api/alerts initially returns empty lists
        HttpRequest getReq = HttpRequest.newBuilder()
            .uri(URI.create("http://127.0.0.1:" + server.getPort() + "/market/api/alerts"))
            .GET()
            .build();
        HttpResponse<String> getResp = client.send(getReq, HttpResponse.BodyHandlers.ofString());
        assertThat(getResp.statusCode()).isEqualTo(200);
        assertThat(getResp.body()).contains("\"rules\":[]");
        assertThat(getResp.body()).contains("\"history\":[]");

        // 2. POST /api/alerts/create creates a new alert
        String createJson = """
            {
                "symbol": "INFY.NS",
                "condition": "ABOVE",
                "targetPrice": 1920.0,
                "triggerMode": "ONE_SHOT",
                "cooldownMinutes": 10,
                "notifyTelegram": true,
                "notifyUi": true
            }
            """;
        HttpRequest createReq = HttpRequest.newBuilder()
            .uri(URI.create("http://127.0.0.1:" + server.getPort() + "/market/api/alerts/create"))
            .header("Content-Type", "application/json")
            .POST(HttpRequest.BodyPublishers.ofString(createJson))
            .build();
        HttpResponse<String> createResp = client.send(createReq, HttpResponse.BodyHandlers.ofString());
        assertThat(createResp.statusCode()).isEqualTo(200);
        assertThat(createResp.body()).contains("\"success\":true");
        assertThat(createResp.body()).contains("\"symbol\":\"INFY.NS\"");
        assertThat(createResp.body()).contains("\"targetPrice\":1920.0");

        // Parse created alert ID
        String body = createResp.body();
        int idIdx = body.indexOf("\"id\":\"") + 6;
        int endIdIdx = body.indexOf("\"", idIdx);
        String alertId = body.substring(idIdx, endIdIdx);

        // 3. POST /api/alerts/toggle pauses the alert
        HttpRequest toggleReq = HttpRequest.newBuilder()
            .uri(URI.create("http://127.0.0.1:" + server.getPort() + "/market/api/alerts/toggle"))
            .header("Content-Type", "application/json")
            .POST(HttpRequest.BodyPublishers.ofString("{\"id\":\"" + alertId + "\",\"active\":false}"))
            .build();
        HttpResponse<String> toggleResp = client.send(toggleReq, HttpResponse.BodyHandlers.ofString());
        assertThat(toggleResp.statusCode()).isEqualTo(200);
        assertThat(toggleResp.body()).contains("\"status\":\"DISABLED\"");

        // 4. POST /api/alerts/telegram/config updates credentials
        String tgConfigJson = """
            {
                "botToken": "987654321:XYZ987654321_token",
                "chatId": "-100234567890",
                "enabled": true
            }
            """;
        HttpRequest tgConfigReq = HttpRequest.newBuilder()
            .uri(URI.create("http://127.0.0.1:" + server.getPort() + "/market/api/alerts/telegram/config"))
            .header("Content-Type", "application/json")
            .POST(HttpRequest.BodyPublishers.ofString(tgConfigJson))
            .build();
        HttpResponse<String> tgConfigResp = client.send(tgConfigReq, HttpResponse.BodyHandlers.ofString());
        assertThat(tgConfigResp.statusCode()).isEqualTo(200);
        assertThat(tgConfigResp.body()).contains("\"success\":true");
        assertThat(tgConfigResp.body()).contains("\"maskedToken\":\"****oken\"");

        // 5. GET /api/alerts/telegram/config queries masked credentials
        HttpRequest getTgReq = HttpRequest.newBuilder()
            .uri(URI.create("http://127.0.0.1:" + server.getPort() + "/market/api/alerts/telegram/config"))
            .GET()
            .build();
        HttpResponse<String> getTgResp = client.send(getTgReq, HttpResponse.BodyHandlers.ofString());
        assertThat(getTgResp.statusCode()).isEqualTo(200);
        assertThat(getTgResp.body()).contains("\"maskedToken\":\"****oken\"");
        assertThat(getTgResp.body()).contains("\"chatId\":\"-100234567890\"");

        // 6. POST /api/alerts/delete deletes the alert
        HttpRequest delReq = HttpRequest.newBuilder()
            .uri(URI.create("http://127.0.0.1:" + server.getPort() + "/market/api/alerts/delete"))
            .header("Content-Type", "application/json")
            .POST(HttpRequest.BodyPublishers.ofString("{\"id\":\"" + alertId + "\"}"))
            .build();
        HttpResponse<String> delResp = client.send(delReq, HttpResponse.BodyHandlers.ofString());
        assertThat(delResp.statusCode()).isEqualTo(200);
        assertThat(delResp.body()).contains("\"success\":true");
    }

    @Test
    @DisplayName("Should serve Portfolio CRUD and validation/error responses under context path")
    void shouldServePortfolioEndpoints() throws Exception {
        // 1. GET /api/portfolio initially returns empty lots
        HttpRequest getReq = HttpRequest.newBuilder()
            .uri(URI.create("http://127.0.0.1:" + server.getPort() + "/market/api/portfolio"))
            .GET()
            .build();
        HttpResponse<String> getResp = client.send(getReq, HttpResponse.BodyHandlers.ofString());
        assertThat(getResp.statusCode()).isEqualTo(200);
        assertThat(getResp.headers().firstValue("Content-Type")).hasValueSatisfying(ct -> assertThat(ct).contains("application/json"));
        assertThat(getResp.body()).isEqualTo("{\"lots\":[]}");

        // 2. POST /api/portfolio/lots/create creates a new holding lot
        String createLotJson = """
            {
                "symbol": "TCS.NS",
                "quantity": 10,
                "buyPrice": 3500.0,
                "buyDate": "2026-12-01",
                "notes": "Long term core"
            }
            """;
        HttpRequest createReq = HttpRequest.newBuilder()
            .uri(URI.create("http://127.0.0.1:" + server.getPort() + "/market/api/portfolio/lots/create"))
            .header("Content-Type", "application/json")
            .POST(HttpRequest.BodyPublishers.ofString(createLotJson))
            .build();
        HttpResponse<String> createResp = client.send(createReq, HttpResponse.BodyHandlers.ofString());
        assertThat(createResp.statusCode()).isEqualTo(200);
        assertThat(createResp.body()).contains("\"success\":true");
        assertThat(createResp.body()).contains("\"symbol\":\"TCS.NS\"");
        assertThat(createResp.body()).contains("\"buyPrice\":3500.0");

        String createBody = createResp.body();
        int lotIdIdx = createBody.indexOf("\"id\":\"") + 6;
        int lotIdEnd = createBody.indexOf("\"", lotIdIdx);
        String lotId = createBody.substring(lotIdIdx, lotIdEnd);

        // 3. POST /api/portfolio/lots/update updates the lot
        String updateLotJson = """
            {
                "id": "%s",
                "quantity": 12,
                "buyPrice": 3450.0,
                "notes": "Averaged down"
            }
            """.formatted(lotId);
        HttpRequest updateReq = HttpRequest.newBuilder()
            .uri(URI.create("http://127.0.0.1:" + server.getPort() + "/market/api/portfolio/lots/update"))
            .header("Content-Type", "application/json")
            .POST(HttpRequest.BodyPublishers.ofString(updateLotJson))
            .build();
        HttpResponse<String> updateResp = client.send(updateReq, HttpResponse.BodyHandlers.ofString());
        assertThat(updateResp.statusCode()).isEqualTo(200);
        assertThat(updateResp.body()).contains("\"success\":true");
        assertThat(updateResp.body()).contains("\"quantity\":12.0");
        assertThat(updateResp.body()).contains("\"buyPrice\":3450.0");

        // 4. POST /api/portfolio/lots/delete removes the lot
        HttpRequest delLotReq = HttpRequest.newBuilder()
            .uri(URI.create("http://127.0.0.1:" + server.getPort() + "/market/api/portfolio/lots/delete"))
            .header("Content-Type", "application/json")
            .POST(HttpRequest.BodyPublishers.ofString("{\"id\":\"" + lotId + "\"}"))
            .build();
        HttpResponse<String> delLotResp = client.send(delLotReq, HttpResponse.BodyHandlers.ofString());
        assertThat(delLotResp.statusCode()).isEqualTo(200);
        assertThat(delLotResp.body()).contains("\"success\":true");
        assertThat(delLotResp.body()).contains("\"deletedId\":\"" + lotId + "\"");

        // 5. DELETE method is also accepted for /lots/delete
        HttpRequest deleteMethodLotReq = HttpRequest.newBuilder()
            .uri(URI.create("http://127.0.0.1:" + server.getPort() + "/market/api/portfolio/lots/delete"))
            .header("Content-Type", "application/json")
            .method("DELETE", HttpRequest.BodyPublishers.ofString("{\"id\":\"non-existent\"}"))
            .build();
        HttpResponse<String> deleteMethodLotResp = client.send(deleteMethodLotReq, HttpResponse.BodyHandlers.ofString());
        assertThat(deleteMethodLotResp.statusCode()).isEqualTo(200);
        assertThat(deleteMethodLotResp.body()).contains("\"success\":false");

        // 6. 400 on invalid buyPrice
        HttpRequest badPriceReq = HttpRequest.newBuilder()
            .uri(URI.create("http://127.0.0.1:" + server.getPort() + "/market/api/portfolio/lots/create"))
            .header("Content-Type", "application/json")
            .POST(HttpRequest.BodyPublishers.ofString("{\"symbol\":\"TCS.NS\",\"buyPrice\":-50}"))
            .build();
        HttpResponse<String> badPriceResp = client.send(badPriceReq, HttpResponse.BodyHandlers.ofString());
        assertThat(badPriceResp.statusCode()).isEqualTo(400);
        assertThat(badPriceResp.body()).contains("\"error\":");

        // 7. 405 on GET /api/portfolio/lots/create
        HttpRequest wrongMethodReq = HttpRequest.newBuilder()
            .uri(URI.create("http://127.0.0.1:" + server.getPort() + "/market/api/portfolio/lots/create"))
            .GET()
            .build();
        HttpResponse<String> wrongMethodResp = client.send(wrongMethodReq, HttpResponse.BodyHandlers.ofString());
        assertThat(wrongMethodResp.statusCode()).isEqualTo(405);

        // 8. 404 on unknown sub-path under /api/portfolio
        HttpRequest unknownReq = HttpRequest.newBuilder()
            .uri(URI.create("http://127.0.0.1:" + server.getPort() + "/market/api/portfolio/unknown"))
            .GET()
            .build();
        HttpResponse<String> unknownResp = client.send(unknownReq, HttpResponse.BodyHandlers.ofString());
        assertThat(unknownResp.statusCode()).isEqualTo(404);

        // 9. 503 when PortfolioController is null
        MarketHttpServer noPortfolioServer = new MarketHttpServer(
            "127.0.0.1",
            0,
            "/market",
            broadcaster,
            controller,
            new AeronTelemetryCollector(),
            alertController
        );
        noPortfolioServer.start();
        try {
            HttpRequest unavailableReq = HttpRequest.newBuilder()
                .uri(URI.create("http://127.0.0.1:" + noPortfolioServer.getPort() + "/market/api/portfolio"))
                .GET()
                .build();
            HttpResponse<String> unavailableResp = client.send(unavailableReq, HttpResponse.BodyHandlers.ofString());
            assertThat(unavailableResp.statusCode()).isEqualTo(503);
            assertThat(unavailableResp.body()).contains("\"error\":");
        } finally {
            noPortfolioServer.stop();
        }
    }

    @Test
    @DisplayName("Should serve /api/portfolio/tax/countries and /api/portfolio/tax/estimate endpoints")
    void shouldServePortfolioTaxEndpoints() throws Exception {
        HttpRequest countriesReq = HttpRequest.newBuilder()
            .uri(URI.create("http://127.0.0.1:" + server.getPort() + "/market/api/portfolio/tax/countries"))
            .GET()
            .build();
        HttpResponse<String> countriesResp = client.send(countriesReq, HttpResponse.BodyHandlers.ofString());
        assertThat(countriesResp.statusCode()).isEqualTo(200);
        assertThat(countriesResp.body()).contains(
            "\"countryCode\":\"IN\"",
            "\"countryCode\":\"US\"",
            "\"countryCode\":\"AE\"",
            "\"countryCode\":\"RU\""
        );

        // Create two lots (one long-term, one short-term) for RELIANCE.NS
        HttpRequest ltReq = HttpRequest.newBuilder()
            .uri(URI.create("http://127.0.0.1:" + server.getPort() + "/market/api/portfolio/lots/create"))
            .header("Content-Type", "application/json")
            .POST(HttpRequest.BodyPublishers.ofString("{\"symbol\":\"RELIANCE.NS\",\"quantity\":10,\"buyPrice\":1000,\"buyDate\":\"2024-01-01\"}"))
            .build();
        assertThat(client.send(ltReq, HttpResponse.BodyHandlers.ofString()).statusCode()).isEqualTo(200);

        HttpRequest stReq = HttpRequest.newBuilder()
            .uri(URI.create("http://127.0.0.1:" + server.getPort() + "/market/api/portfolio/lots/create"))
            .header("Content-Type", "application/json")
            .POST(HttpRequest.BodyPublishers.ofString("{\"symbol\":\"RELIANCE.NS\",\"quantity\":5,\"buyPrice\":1200,\"buyDate\":\"2026-06-01\"}"))
            .build();
        assertThat(client.send(stReq, HttpResponse.BodyHandlers.ofString()).statusCode()).isEqualTo(200);

        HttpRequest estReq = HttpRequest.newBuilder()
            .uri(URI.create("http://127.0.0.1:" + server.getPort() + "/market/api/portfolio/tax/estimate"))
            .header("Content-Type", "application/json")
            .POST(HttpRequest.BodyPublishers.ofString("{\"countryCode\":\"IN\",\"symbol\":\"RELIANCE.NS\",\"sellPrice\":1500,\"sellDate\":\"2026-12-09\",\"applyExemption\":true,\"includeCess\":true}"))
            .build();
        HttpResponse<String> estResp = client.send(estReq, HttpResponse.BodyHandlers.ofString());
        assertThat(estResp.statusCode()).isEqualTo(200);
        assertThat(estResp.body())
            .contains("\"success\":true", "\"shortTermQuantity\":5.0", "\"longTermQuantity\":10.0", "\"shortTermTotalTax\":312.0")
            .contains("\"netProfitAfterTax\":", "\"splitByHoldingPeriod\":true");

        // US, AE, RU estimates all return 200
        for (String cc : List.of("US", "AE", "RU")) {
            HttpRequest ccReq = HttpRequest.newBuilder()
                .uri(URI.create("http://127.0.0.1:" + server.getPort() + "/market/api/portfolio/tax/estimate"))
                .header("Content-Type", "application/json")
                .POST(HttpRequest.BodyPublishers.ofString("{\"countryCode\":\"" + cc + "\",\"symbol\":\"RELIANCE.NS\",\"sellPrice\":1500,\"sellDate\":\"2026-12-09\"}"))
                .build();
            HttpResponse<String> ccResp = client.send(ccReq, HttpResponse.BodyHandlers.ofString());
            assertThat(ccResp.statusCode()).isEqualTo(200);
            assertThat(ccResp.body()).contains("\"success\":true", "\"countryCode\":\"" + cc + "\"");
        }

        // Unsupported country ZZ returns 400 with helpful error message
        HttpRequest unknownCountryReq = HttpRequest.newBuilder()
            .uri(URI.create("http://127.0.0.1:" + server.getPort() + "/market/api/portfolio/tax/estimate"))
            .header("Content-Type", "application/json")
            .POST(HttpRequest.BodyPublishers.ofString("{\"countryCode\":\"ZZ\",\"symbol\":\"RELIANCE.NS\",\"sellPrice\":1500}"))
            .build();
        HttpResponse<String> unknownCountryResp = client.send(unknownCountryReq, HttpResponse.BodyHandlers.ofString());
        assertThat(unknownCountryResp.statusCode()).isEqualTo(400);
        assertThat(unknownCountryResp.body()).contains("Unsupported");
    }

    @Test
    @DisplayName("Should serve dedicated Portfolio & Tax Estimator page at /portfolio")
    void shouldServePortfolioPage() throws Exception {
        for (String suffix : List.of("/market/portfolio", "/market/portfolio/", "/market/portfolio.html")) {
            HttpRequest req = HttpRequest.newBuilder()
                .uri(URI.create("http://127.0.0.1:" + server.getPort() + suffix))
                .GET()
                .build();
            HttpResponse<String> resp = client.send(req, HttpResponse.BodyHandlers.ofString());
            assertThat(resp.statusCode()).isEqualTo(200);
            assertThat(resp.headers().firstValue("Content-Type")).hasValueSatisfying(ct -> assertThat(ct).contains("text/html"));
            assertThat(resp.body()).contains("pf-tax-panel");
            assertThat(resp.body()).contains("pf-tax-country-select");
            assertThat(resp.body()).contains("pf-add-modal");
            assertThat(resp.body()).contains("pf-tax-modal");
            assertThat(resp.body()).contains("btn-pf-add-holding");
            assertThat(resp.body()).contains("pf-add-card-title");
            assertThat(resp.body()).contains("/api/portfolio/tax/countries");
            assertThat(resp.body()).contains("/api/portfolio/tax/estimate");
            assertThat(resp.body()).contains("/api/portfolio");
            assertThat(resp.body()).contains("storageStatusBtn");
            assertThat(resp.body()).contains("storageModal");
        }
    }

    @Test
    @DisplayName("Should return 503 for /api/storage/* when StorageController is not configured")
    void shouldReturn503WhenStorageControllerMissing() throws Exception {
        HttpRequest req = HttpRequest.newBuilder()
            .uri(URI.create("http://127.0.0.1:" + server.getPort() + "/market/api/storage/status"))
            .GET()
            .build();
        HttpResponse<String> resp = client.send(req, HttpResponse.BodyHandlers.ofString());
        assertThat(resp.statusCode()).isEqualTo(503);
        assertThat(resp.body()).contains("error");
    }

    @Test
    @DisplayName("Should serve /api/storage/* endpoints under both /market and root / context paths")
    void shouldServeStorageEndpointsUnderContextAndRoot() throws Exception {
        for (String ctx : List.of("/market", "/")) {
            java.nio.file.Path tempDir = java.nio.file.Files.createTempDirectory("storage-http-test-");
            MachineKeyStore keyStore = new MachineKeyStore(tempDir.resolve(".master.key"), "test-passphrase");
            InMemoryPostgresBackend fakePg = new InMemoryPostgresBackend();
            StorageManager storageManager = new StorageManager(
                tempDir.resolve("market-store.json.enc"),
                tempDir.resolve("legacy-portfolio.json"),
                tempDir.resolve("postgres.creds.enc"),
                tempDir.resolve("storage-mode.json"),
                keyStore,
                creds -> fakePg
            );
            WatchlistRepository wlRepo = new WatchlistRepository(
                storageManager.activeBackend(), provider, List.of("RELIANCE.NS")
            );
            PortfolioRepository pfRepo = new PortfolioRepository(storageManager.activeBackend(), provider);
            storageManager.attachRepositories(wlRepo, pfRepo);

            DynamicWatchlistController wlController = new DynamicWatchlistController(provider, wlRepo);
            PortfolioController pfController = new PortfolioController(pfRepo);
            StorageController storageController = new StorageController(storageManager);

            MarketHttpServer storageServer = new MarketHttpServer(
                "127.0.0.1",
                0,
                ctx,
                broadcaster,
                wlController,
                new AeronTelemetryCollector(),
                alertController,
                pfController,
                storageController
            );
            storageServer.start();
            try {
                String base = ctx.equals("/") ? "" : ctx;
                String origin = "http://127.0.0.1:" + storageServer.getPort() + base;

                // 1. GET /api/storage/status
                HttpResponse<String> statusResp = client.send(
                    HttpRequest.newBuilder().uri(URI.create(origin + "/api/storage/status")).GET().build(),
                    HttpResponse.BodyHandlers.ofString()
                );
                assertThat(statusResp.statusCode()).isEqualTo(200);
                assertThat(statusResp.body()).contains("\"success\":true", "\"mode\":\"LOCAL_ENCRYPTED\"");

                // 2. POST /api/storage/postgres/test
                String pgPayload = "{\"host\":\"localhost\",\"port\":5432,\"database\":\"tmm\",\"username\":\"tmm\",\"password\":\"secret123\",\"sslMode\":\"prefer\",\"schema\":\"public\"}";
                HttpResponse<String> testResp = client.send(
                    HttpRequest.newBuilder()
                        .uri(URI.create(origin + "/api/storage/postgres/test"))
                        .header("Content-Type", "application/json")
                        .POST(HttpRequest.BodyPublishers.ofString(pgPayload))
                        .build(),
                    HttpResponse.BodyHandlers.ofString()
                );
                assertThat(testResp.statusCode()).isEqualTo(200);
                assertThat(testResp.body()).contains("\"success\":true", "\"connected\":true");

                // 3. POST /api/storage/postgres/config (masks password)
                HttpResponse<String> cfgResp = client.send(
                    HttpRequest.newBuilder()
                        .uri(URI.create(origin + "/api/storage/postgres/config"))
                        .header("Content-Type", "application/json")
                        .POST(HttpRequest.BodyPublishers.ofString(pgPayload))
                        .build(),
                    HttpResponse.BodyHandlers.ofString()
                );
                assertThat(cfgResp.statusCode()).isEqualTo(200);
                assertThat(cfgResp.body()).contains("\"success\":true", "\"postgresConfigured\":true");
                assertThat(cfgResp.body()).doesNotContain("secret123");

                // 4. POST /api/storage/migrate
                HttpResponse<String> migResp = client.send(
                    HttpRequest.newBuilder()
                        .uri(URI.create(origin + "/api/storage/migrate"))
                        .header("Content-Type", "application/json")
                        .POST(HttpRequest.BodyPublishers.ofString("{\"strategy\":\"MERGE\"}"))
                        .build(),
                    HttpResponse.BodyHandlers.ofString()
                );
                assertThat(migResp.statusCode()).isEqualTo(200);
                assertThat(migResp.body()).contains("\"success\":true", "\"mode\":\"POSTGRES\"", "\"strategy\":\"MERGE\"");

                // 5. Validation error -> 400
                HttpResponse<String> badResp = client.send(
                    HttpRequest.newBuilder()
                        .uri(URI.create(origin + "/api/storage/postgres/config"))
                        .header("Content-Type", "application/json")
                        .POST(HttpRequest.BodyPublishers.ofString("{\"host\":\"\"}"))
                        .build(),
                    HttpResponse.BodyHandlers.ofString()
                );
                assertThat(badResp.statusCode()).isEqualTo(400);
                assertThat(badResp.body()).contains("error");

                // 6. Wrong method -> 405
                HttpResponse<String> methodResp = client.send(
                    HttpRequest.newBuilder().uri(URI.create(origin + "/api/storage/status")).POST(HttpRequest.BodyPublishers.noBody()).build(),
                    HttpResponse.BodyHandlers.ofString()
                );
                assertThat(methodResp.statusCode()).isEqualTo(405);

                // 7. Unknown subpath -> 404
                HttpResponse<String> notFoundResp = client.send(
                    HttpRequest.newBuilder().uri(URI.create(origin + "/api/storage/unknown")).GET().build(),
                    HttpResponse.BodyHandlers.ofString()
                );
                assertThat(notFoundResp.statusCode()).isEqualTo(404);
            } finally {
                storageServer.stop();
                pfRepo.close();
                storageManager.close();
            }
        }
    }

    private static final class InMemoryPostgresBackend implements MarketStorageBackend {
        private final java.util.LinkedHashSet<String> watchlist = new java.util.LinkedHashSet<>();
        private final java.util.Map<String, market.portfolio.HoldingLot> lots = new java.util.LinkedHashMap<>();

        @Override public StorageMode mode() { return StorageMode.POSTGRES; }
        @Override public synchronized List<String> loadWatchlist() { return List.copyOf(watchlist); }
        @Override public synchronized void addWatchlistSymbol(String symbol) { watchlist.add(symbol); }
        @Override public synchronized void removeWatchlistSymbol(String symbol) { watchlist.remove(symbol); }
        @Override public synchronized void saveWatchlist(List<String> symbols) {
            watchlist.clear();
            watchlist.addAll(symbols);
        }
        @Override public synchronized List<market.portfolio.HoldingLot> loadLots() { return List.copyOf(lots.values()); }
        @Override public synchronized void upsertLot(market.portfolio.HoldingLot lot) { lots.put(lot.id(), lot); }
        @Override public synchronized boolean deleteLot(String id) { return lots.remove(id) != null; }
        @Override public synchronized void replaceAll(List<String> wl, List<market.portfolio.HoldingLot> newLots) {
            watchlist.clear();
            watchlist.addAll(wl);
            lots.clear();
            for (market.portfolio.HoldingLot lot : newLots) {
                lots.put(lot.id(), lot);
            }
        }
        @Override public void testConnection() {}
        @Override public void close() {}
    }
}
