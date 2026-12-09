# ⚡ Track My Market

[![Java 25](https://img.shields.io/badge/Java-25%20Virtual%20Threads-ED8B00?style=for-the-badge&logo=openjdk&logoColor=white)](https://openjdk.org/)
[![Aeron IPC](https://img.shields.io/badge/Aeron-IPC%201.46-00ADD8?style=for-the-badge&logo=go&logoColor=white)](https://github.com/real-logic/aeron)
[![SBE v1](https://img.shields.io/badge/SBE-Zero%20Allocation-10b981?style=for-the-badge)](https://github.com/real-logic/simple-binary-encoding)
[![Docker Compose](https://img.shields.io/badge/Docker-Compose%20Ready-2496ED?style=for-the-badge&logo=docker&logoColor=white)](https://www.docker.com/)
[![Nginx Ingress](https://img.shields.io/badge/Nginx-Reverse%20Proxy-009639?style=for-the-badge&logo=nginx&logoColor=white)](https://nginx.org/)
[![GitHub Pages](https://img.shields.io/badge/Live%20Demo-GitHub%20Pages-38bdf8?style=for-the-badge&logo=github&logoColor=white)](https://abhishekraha.github.io/track-my-market/)
[![Developer: Abhishek Raha](https://img.shields.io/badge/Developer-Abhishek%20Raha-38bdf8?style=for-the-badge&logo=github&logoColor=white)](https://abhishekraha.github.io/AbhishekRaha/)
[![License: Apache 2.0](https://img.shields.io/badge/License-Apache%202.0-blue.svg?style=for-the-badge)](LICENSE)

> **A pluggable financial market data engine built using Real Logic Aeron IPC, Zero-Allocation Simple Binary Encoding (SBE v1), and Java 25 Virtual Threads.**  
> Designed with a decoupled, modular architecture so developers can easily plug in custom exchange feeds, lower-latency hardware/kernel-bypass transports, or specialized order book adapters. Streams real-time quotes and historical price action across NSE/BSE, US Equities, and Global Indices with **zero KYC, zero Demat account requirements, and zero API keys.**  
> Ships with a live trading desk, rule-based alerts with Telegram delivery, portfolio P&L tracking, and a modular capital-gains tax visualizer for India, the US, Dubai/UAE, and Russia.

---

### 🌐 Live Landing Page & Trading Desk Preview
Visit the interactive showcase hosted on GitHub Pages:  
👉 **[https://abhishekraha.github.io/track-my-market/](https://abhishekraha.github.io/track-my-market/)**

---

## 🏛️ System Architecture

```mermaid
flowchart LR
    subgraph Market["Public Market Ingestion"]
        P1["NSE / BSE Ingestor"]
        P2["Global Market Ingestor"]
        FX["Live FX Converter"]
    end

    subgraph Core["High-Frequency Core Engine (Java 25)"]
        SBE_ENC["SBE v1 Direct Buffer Encoder"]
        AERON_PUB["Aeron Publication Ring Buffer"]
        AERON_SUB["Aeron Subscription Poller"]
        SBE_DEC["SBE v1 Zero-Copy Decoder"]
        BROADCAST["SSE Virtual Thread Broadcaster"]
    end

    subgraph Ingress["Two-Tier Ingress (Nginx)"]
        NGINX["Nginx Proxy (:8082)<br/>gzip + unbuffered SSE"]
    end

    subgraph Client["Trader Terminal (Browser)"]
        TV_CHART["Lightweight Charts<br/>(1H - 5Y + Fallback Canvas)"]
        FX_FLIP["Currency Flip Engine<br/>(Local & Native / Auto Geolocation)"]
        TZ_FLIP["Timezone Toggle<br/>(Market Native vs Local IST/ET/GMT)"]
    end

    P1 & P2 -->|Poll Ticks| SBE_ENC
    SBE_ENC -->|Zero-Copy| AERON_PUB
    AERON_PUB -->|Shared Memory IPC < 1 µs| AERON_SUB
    AERON_SUB --> SBE_DEC
    SBE_DEC --> BROADCAST
    BROADCAST -->|Port 8080| NGINX
    FX -->|Port 8080| NGINX
    NGINX -->|HTTP & SSE Stream| Client
```

---

## 🚀 Key Highlights & Architectural Advantages

- **🔌 Pluggable & Extensible Architecture**: Decoupled interface boundaries (`MarketEventBus`, `MarketDataProvider`, `FragmentHandler`) allow developers to easily plug in custom exchange gateways, proprietary low-latency multicast adapters (e.g. Aeron UDP / InfiniBand), or specialized order-book implementations.
- **⚡ Embedded Real Logic Aeron IPC**: High-throughput, mechanical-sympathetic IPC communication over memory-mapped files without kernel context switching. Sub-microsecond ring buffer transit latency.
- **📦 Zero-Allocation SBE v1 Encoding**: Compact binary wire format encoding prices and timestamps directly into off-heap direct byte buffers (`UnsafeBuffer`), eliminating GC allocation overhead during tick broadcasting.
- **🧵 Java 25 Virtual Threads (`Thread.ofVirtual()`)**: Millions of lightweight concurrent threads handling persistent Server-Sent Events (SSE) connections and HTTP client quote polling simultaneously without thread pool starvation.
- **🛡️ Two-Tier Ingress Architecture**: Production-grade Nginx reverse proxy fronting the Java engine. Delivers Gzip compression for static assets, protects internal Aeron media driver threads, and buffers-free SSE streaming (`proxy_buffering off;`).
- **💱 Real-Time Currency Flip**: Seamlessly converts asset native currencies (INR, USD, GBP, EUR, etc.) into the user's browser-detected local currency (or arbitrary target currency via right-click cycling) with live `/api/fx` backend rates.
- **🕒 Dual-Engine Timezone Modes**: Instant toggle between Exchange Native Market Time (e.g. IST for NSE, ET for NASDAQ) and User Browser Local Time.
- **📈 Zero-Layout-Shift Interactive Charts**: High-performance TradingView Lightweight Charts supporting 13 timeframes (1H, 3H, 6H, 12H, 1D, 3D, 1W, 1M, 6M, 1Y, 3Y, 5Y, ALL) with pixel-locked HUD metrics to prevent layout thrashing and an automatic Canvas fallback.
- **🔔 Rule-Based Alerting & Telegram Dispatch**: Edge-triggered `ABOVE`/`BELOW` alerts with one-shot and auto-rearming recurring modes, configurable cooldowns, persisted history, chart-click prefill, and optional Telegram notifications.
- **💼 Portfolio P&L Tracker**: Multi-lot holdings with live unrealized and day's P&L, FX-aware aggregation, atomic JSON persistence, and auto-subscription of held symbols.
- **🧾 Modular Capital-Gains Tax Visualizer**: Simulated "Visualize Sell" with FIFO lot allocation, short-term/long-term splits, net payout after tax, per-lot LTCG eligibility dates, and a "wait until long-term" savings projection. Country rules are pluggable modules for **India, US, Dubai/UAE, and Russia**, including domestic vs foreign-asset treatment.
- **🔓 Unrestricted Public Ingestion**: Real-time tick generation and market tracking with zero proprietary broker authentication or Demat account dependencies.

---

## 💼 Portfolio & Capital-Gains Tax Desk

The header **Portfolio** pill opens a dedicated desk at `/portfolio`:

- Add, edit, and delete holding lots (symbol, buy date, buy price, quantity, notes).
- Live unrealized P&L, day's P&L, and portfolio summary with FX conversion.
- **Visualize Sell** simulates a sale without mutating holdings: FIFO allocation, short-term vs long-term split, tax, **net payout after tax**, and holding-period timelines.
- **If held until long-term** shows the eligibility date, days remaining, projected tax, savings, and payout.
- Tax domiciles: **India (IN)**, **United States (US)**, **Dubai/UAE (AE)**, **Russia (RU)** — with automatic domestic vs foreign-asset rules (e.g. US stocks held by an Indian resident use the 24-month foreign-asset threshold).

> Tax figures are simplified estimates for planning, not tax advice. State taxes, surcharges, DTAA credits, indexation, and FX-adjusted cost basis are not modelled.

---

## 📊 Benchmark Metrics

| Metric | Track My Market Engine | Traditional REST / WebSockets |
| :--- | :--- | :--- |
| **Aeron IPC Bus Transit** | **< 850 nanoseconds** | ~2–15 milliseconds |
| **Garbage Collector Stalls** | **0.00 ms (Zero Allocation)** | Periodic Stop-The-World (GC spikes) |
| **Encoding Wire Format** | **Simple Binary Encoding (SBE)** | JSON / XML (heavy string parsing) |
| **SSE Client Concurrency** | **10,000+ Virtual Threads** | Limited by OS platform threads |
| **Data Ingestion Friction** | **Zero KYC / No Demat Required** | Mandatory Broker KYC & Paid APIs |

---

## 🛠️ Quickstart

### Option 1: Docker Compose (Recommended)

Run the full production stack (Aeron Engine + Nginx reverse proxy):

```bash
# 1. Clone repository
git clone https://github.com/abhishekraha/track-my-market.git
cd track-my-market

# 2. Build and launch services in background
docker compose up -d --build

# 3. Access the trading desk
# Nginx Reverse Proxy (Gzip + Ingress): http://localhost:8082/
# Direct High-Throughput Java Engine:    http://localhost:8080/
```

### Option 2: Local Gradle Execution

Requirements: **Java 25 (Temurin / OpenJDK)**

```bash
# Build binary distribution and run Web UI trading desk
./gradlew run --args="--enable-ui"

# Open trading dashboard
http://localhost:8080/

# Open the portfolio & tax desk
http://localhost:8080/portfolio
```

### Option 3: Headless CLI Latency Monitor

Run a zero-overhead console terminal that streams raw Aeron IPC frames and nanosecond transit telemetry to stdout:

```bash
./gradlew run
```

---

## 📡 REST & Streaming APIs

| Endpoint | Method | Description |
| :--- | :--- | :--- |
| `/` | `GET` | Trading desk page (quotes, charts, alerts). |
| `/portfolio` | `GET` | Portfolio P&L & capital-gains tax desk. |
| `/api/stream` | `GET` | **Server-Sent Events (SSE)** initial snapshot followed by live decoded SBE ticks. |
| `/api/symbols` | `GET` / `POST` / `DELETE` | List, add, or remove watchlist symbols. |
| `/api/search` | `GET` | Symbol search (`?q=TCS`). |
| `/api/chart` | `GET` | Historical candles & intraday points (`?symbol=TCS.NS&timeframe=1d`). |
| `/api/fx` | `GET` | Live cross-currency foreign exchange rates against USD base. |
| `/api/aeron/stats` | `GET` | Aeron telemetry snapshot. |
| `/api/alerts` | `GET` / `POST` | List alerts; POST `/create`, `/update`, `/toggle`, `/delete`. |
| `/api/alerts/telegram/config` | `GET` / `POST` | Read (masked) or save Telegram configuration. |
| `/api/alerts/telegram/test` | `POST` | Send a Telegram test message. |
| `/api/portfolio` | `GET` | List holding lots. |
| `/api/portfolio/lots/create` | `POST` | Create a holding lot. |
| `/api/portfolio/lots/update` | `POST` | Update a holding lot. |
| `/api/portfolio/lots/delete` | `POST` / `DELETE` | Delete a holding lot. |
| `/api/portfolio/tax/countries` | `GET` | Supported tax domiciles and rule metadata. |
| `/api/portfolio/tax/estimate` | `POST` | Simulate a sell and estimate capital-gains tax, net payout, and LTCG wait projection. |

All paths are prefixed by the configured context path (default `/`, e.g. `/market/api/...`). Validation errors return HTTP `400` with `{"error":"..."}`.

---

## ⚙️ Environment Configuration

| Variable | Default | Purpose |
| :--- | :--- | :--- |
| `MARKET_SYMBOLS` | `RELIANCE.NS,TCS.NS,INFY.NS,HDFCBANK.NS` | Comma-separated list of active symbols to stream on startup. |
| `MARKET_POLL_INTERVAL_MS` | `3000` | Ingestion poll frequency in milliseconds. |
| `MARKET_UI_ENABLED` | `false` (`true` in Docker, or pass `--enable-ui`) | Enables embedded HTTP server & SSE dispatcher. |
| `MARKET_SERVER_PORT` | `8080` | Internal Java server listening port. |
| `MARKET_SERVER_BIND_HOST` | `0.0.0.0` | Bind address for the HTTP server. |
| `MARKET_SERVER_CONTEXT_PATH` | `/` | URL prefix (e.g. `/market` behind a reverse proxy). |
| `YAHOO_FINANCE_BASE_URL` | `https://query1.finance.yahoo.com` | Yahoo Finance API base URL. |
| `TELEGRAM_BOT_TOKEN` | empty | Telegram bot token for alert delivery (optional; can also be saved via the UI). |
| `TELEGRAM_CHAT_ID` | empty | Telegram target chat id for alert delivery. |

All variables can also be supplied as JVM system properties (`-Dmarket.server.port=...`, etc.).

---

## 📂 Project Structure

```
track-my-market/
├── AGENTS.md                      # Canonical vendor-agnostic agent/contributor guide
├── CLAUDE.md, GEMINI.md, ...      # Vendor-specific pointers to AGENTS.md
├── .github/                       # GitHub config + Copilot instruction pointer
├── docs/                          # GitHub Pages showcase & documentation
│   ├── AGENTS.md                  # Pointer to the root AGENTS.md
│   ├── ROADMAP.md                 # Engineering milestones
│   ├── index.html                 # Interactive landing page & trading desk preview
│   └── .nojekyll                  # GitHub Pages static bypass
├── nginx/
│   └── nginx.conf                 # Ingress proxy config (gzip, unbuffered SSE)
├── src/
│   ├── main/
│   │   ├── java/market/           # Java 25 Aeron & SBE financial engine
│   │   │   ├── MarketApp.java     # Application entrypoint & virtual thread orchestration
│   │   │   ├── alert/             # Alert rules, edge engine, Telegram, JSON codec
│   │   │   ├── bus/               # Event bus abstractions & Aeron IPC ring buffer
│   │   │   ├── consumer/          # Zero-copy SBE decoders & latency metric monitors
│   │   │   ├── portfolio/         # Holdings, persistence, controller, JSON codec
│   │   │   │   └── tax/           # Modular per-country capital-gains calculators
│   │   │   ├── producer/          # High-frequency quote publishers
│   │   │   ├── provider/          # Yahoo Finance & public market feed connectors
│   │   │   └── web/               # Embedded HttpServer, SSE stream & dynamic watchlist
│   │   └── resources/
│   │       ├── market-data-schema.xml # SBE XML schema definition (MarketTick)
│   │       └── web/               # index.html (trading desk) + portfolio.html (tax desk)
│   └── test/java/market/          # JUnit 5 + AssertJ test suites
├── build.gradle.kts               # Gradle build script with SBE stub generation
├── docker-compose.yml             # Orchestration: Java engine (8080) + Nginx (8082)
└── Dockerfile                     # Multi-stage Eclipse Temurin 25 JRE container
```

---

## 🤖 Agent & Contributor Docs

- **[`AGENTS.md`](AGENTS.md)** — canonical, vendor-agnostic engineering guide: architecture, commands, conventions, API contracts, tax-engine rules, and verification protocol.
- `CLAUDE.md`, `GEMINI.md`, `.github/copilot-instructions.md`, `.cursor/rules/`, `.windsurf/rules/`, `.clinerules`, `CONVENTIONS.md`, `.junie/`, `.amazonq/`, `.roo/`, `.agent/` — thin vendor-specific pointers to `AGENTS.md`.
- **[`docs/ROADMAP.md`](docs/ROADMAP.md)** — phase status and backlog.

---

## 👨‍💻 Developer & Author

**Abhishek Raha**  
*Senior Backend Engineer & Enterprise Architect*

- 🌐 **Portfolio & Works**: [https://abhishekraha.github.io/AbhishekRaha/](https://abhishekraha.github.io/AbhishekRaha/)
- 💼 **LinkedIn**: [linkedin.com/in/abhishek-raha](https://www.linkedin.com/in/abhishek-raha/)
- 🐙 **GitHub**: [@abhishekraha](https://github.com/abhishekraha)
- 🐦 **X (Twitter)**: [@abhishek_raha_](https://x.com/abhishek_raha_)
- ✉️ **Email**: [abhishekraha0001@gmail.com](mailto:abhishekraha0001@gmail.com)

Senior Backend Engineer with 7+ years of experience engineering high-throughput distributed systems, low-latency financial/market event architectures, cloud infrastructure on GCP, and AI-assisted developer workflows.

---

## 📄 License

Distributed under the **Apache License, Version 2.0**. See [`LICENSE`](LICENSE) for details.
