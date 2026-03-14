# Reporting Tool

A plug-and-play event staging and reporting service built with **Java 17** and **Spring Boot 3.2**.

The system solves a common fintech problem: front-end applications fire business events (KYC submitted, loan approved, agent action taken, etc.) but there is no single place that records the **current state** of a customer or tracks their journey through an application. Querying 7 different tables to answer "what step is this customer on?" is slow and error-prone.

This service fixes that by:
- Accepting events from any source through a simple REST API.
- Maintaining a real-time `customer_state` table — one row per customer, one DB query for current state.
- Periodically flushing staged events to durable cloud storage (local filesystem or AWS S3).
- Generating pre-defined management reports (daily, monthly, customer journey) on schedule or on demand.
- Exposing a full controller CLI so every part of the pipeline can be operated manually.

---

## Table of Contents

1. [Prerequisites](#prerequisites)
2. [Project Structure](#project-structure)
3. [Build](#build)
4. [Configuration](#configuration)
5. [Running the Service](#running-the-service)
   - [Web Server Mode](#web-server-mode)
   - [CLI Mode](#cli-mode)
6. [Report Builder UI](#report-builder-ui)
7. [REST API Reference](#rest-api-reference)
8. [CLI Command Reference](#cli-command-reference)
9. [Cron Schedules](#cron-schedules)
10. [Report Definitions](#report-definitions)
11. [Adding a Custom Report](#adding-a-custom-report)
12. [Storage Backends](#storage-backends)
13. [Postman Collection](#postman-collection)
14. [Design Documents](#design-documents)

---

## Prerequisites

| Tool   | Minimum version |
|--------|----------------|
| Java   | 17             |
| Maven  | 3.8            |
| AWS CLI| Only if using S3 backend |

---

## Project Structure

```
reportingTool/
├── pom.xml
├── README.md
├── HLD.md
├── LLD.md
└── src/main/
    ├── resources/
    │   ├── application.properties          # Main config (env-variable driven)
    │   └── application-cli.properties      # Overrides for CLI mode (no web server)
    └── java/com/reportingtool/
        ├── ReportingToolApplication.java   # Spring Boot entry point
        ├── config/
        │   └── AppProperties.java          # Typed @ConfigurationProperties bean
        ├── db/
        │   ├── DatabaseClient.java         # All SQLite operations via JdbcTemplate
        │   └── model/
        │       ├── StagedEvent.java        # Java record — one raw staged event
        │       └── CustomerState.java      # Java record — current state of a customer
        ├── api/
        │   ├── EventController.java        # REST endpoints (/events, /events/batch, /events/state)
        │   └── dto/
        │       ├── EventRequest.java       # Single-event request body
        │       └── BatchEventRequest.java  # Batch-event request body
        ├── staging/
        │   ├── StagingProcessor.java       # Flush logic + @Scheduled cron
        │   └── storage/
        │       ├── StorageAdapter.java         # Interface — write() and readAll()
        │       ├── LocalStorageAdapter.java    # Writes JSON files to disk
        │       ├── S3StorageAdapter.java        # Uploads JSON to AWS S3
        │       └── StorageAdapterFactory.java   # Spring @Bean — picks the right adapter
        ├── reports/
        │   ├── ReportDefinition.java           # Interface — name(), description(), generate()
        │   ├── ReportEngine.java               # Registry + runner + @Scheduled report jobs
        │   └── definitions/
        │       ├── DailyEventsReport.java
        │       ├── MonthlySummaryReport.java
        │       └── CustomerJourneyReport.java
        └── cli/
            ├── CliRunner.java                  # ApplicationRunner active on profile=cli
            └── commands/
                ├── FlushCommand.java
                ├── ReportCommand.java
                ├── ReportsListCommand.java
                ├── StateCommand.java
                └── StatusCommand.java
```

---

## Build

```bash
# Clone / open the project
cd reportingTool

# Compile and package (skip tests for a quick build)
mvn clean package -DskipTests

# With tests
mvn clean package
```

The fat JAR is produced at `target/reporting-tool-1.0.0.jar`.

---

## Configuration

All settings are read from `application.properties` and can be overridden with environment variables or JVM system properties.

| Property (application.properties)  | Environment Variable  | Default              | Description                                      |
|------------------------------------|-----------------------|----------------------|--------------------------------------------------|
| `server.port`                      | `PORT`                | `3000`               | HTTP port for the web server                     |
| `spring.datasource.url`            | `DB_PATH`             | `staging.db`         | Path to the SQLite database file                 |
| `app.storage-backend`              | `STORAGE_BACKEND`     | `local`              | `local` or `s3`                                  |
| `app.local-storage-path`           | `LOCAL_STORAGE_PATH`  | `./storage`          | Root directory for the local storage backend     |
| `app.s3-bucket`                    | `S3_BUCKET`           | _(empty)_            | S3 bucket name — required when backend is `s3`   |
| `app.s3-region`                    | `S3_REGION`           | `us-east-1`          | AWS region for S3                                |
| `app.s3-prefix`                    | `S3_PREFIX`           | `events/`            | Key prefix inside the S3 bucket                  |
| `app.reports-output-path`          | `REPORTS_OUTPUT_PATH` | `./reports`          | Directory where report JSON files are saved      |
| `app.cron.staging`                 | `STAGING_CRON`        | `0 */5 * * * *`      | How often to flush staging → storage (6-field)   |
| `app.cron.daily-report`            | `DAILY_REPORT_CRON`   | `0 0 6 * * *`        | Daily report generation schedule (6-field)       |
| `app.cron.monthly-report`          | `MONTHLY_REPORT_CRON` | `0 0 6 1 * *`        | Monthly report generation schedule (6-field)     |

> **Note on cron format:** Spring Boot uses a 6-field cron expression: `seconds minutes hours day-of-month month day-of-week`. Standard Unix cron is 5 fields. Always include the leading seconds field.

### Override examples

```bash
# Override via environment variables
PORT=8080 STORAGE_BACKEND=s3 S3_BUCKET=my-events-bucket java -jar target/reporting-tool-1.0.0.jar

# Override via JVM system properties
java -Dserver.port=8080 -Dapp.storage-backend=s3 -jar target/reporting-tool-1.0.0.jar
```

---

## Running the Service

### Web Server Mode

```bash
java -jar target/reporting-tool-1.0.0.jar
```

On startup:
- The SQLite schema is created (if not already present).
- The HTTP server starts on the configured port.
- All cron jobs are registered:
  - Staging flush (default: every 5 minutes)
  - Daily report (default: 06:00 every day)
  - Monthly report (default: 06:00 on the 1st of each month)

You should see:

```
[main] c.r.ReportingToolApplication  : Started ReportingToolApplication
[main] c.r.db.DatabaseClient          : Database schema initialised.
[main] c.r.reports.ReportEngine       : Report registered: daily-events
[main] c.r.reports.ReportEngine       : Report registered: monthly-summary
[main] c.r.reports.ReportEngine       : Report registered: customer-journey
```

### Verify the server is up

```bash
curl http://localhost:3000/events/health
# {"status":"ok","timestamp":"2026-03-14T10:00:00Z"}
```

---

### CLI Mode

Pass `--spring.profiles.active=cli` before any command. In CLI mode the HTTP server and cron jobs are **not started** — the command runs and the process exits immediately.

```bash
JAR="java -jar target/reporting-tool-1.0.0.jar --spring.profiles.active=cli"
```

---

## Report Builder UI

A React + TypeScript single-page application ships alongside the backend in the `ui/` directory. It gives anyone on the team a visual way to query events without writing code or running CLI commands.

### Features

| Feature | Details |
|---|---|
| **Field picker** | Checkbox list of all available event fields; Select All / Deselect All; shows count of selected fields |
| **Date range** | From / To date pickers; defaults to the last 30 days |
| **Generate Report** | Disabled until at least one field is selected and the date range is valid |
| **Sortable table** | Click any column header to sort ascending ▲; click again for descending ▼; sort indicator always visible |
| **Pagination** | 50 rows per page with numbered page buttons and first/last jump buttons |
| **CSV export** | Downloads the full result set (all pages, current sort order) as a `.csv` file |
| **Responsive** | Sidebar stacks above the table on screens narrower than 768 px |

### Running the UI (development)

The UI proxies all `/api` requests to the Spring Boot backend, so both must be running at the same time.

**Terminal 1 — backend:**
```bash
java -jar target/reporting-tool-1.0.0.jar
# Listening on http://localhost:3000
```

**Terminal 2 — frontend:**
```bash
cd ui
npm install      # first time only
npm run dev
# Open http://localhost:5173
```

### Building for production (single process)

```bash
cd ui
npm run build          # compiles TypeScript and writes output to src/main/resources/static/
cd ..
mvn package -DskipTests
java -jar target/reporting-tool-1.0.0.jar
# Both API and UI are served from http://localhost:3000
```

### UI project structure

```
ui/
├── package.json                   # React 18 + Vite + TypeScript
├── vite.config.ts                 # Dev proxy → :3000, prod build → src/main/resources/static/
├── tsconfig.json
├── index.html
└── src/
    ├── main.tsx                   # React entry point
    ├── App.tsx                    # Main layout — holds all state, calls the API
    ├── App.css                    # Complete stylesheet (no external CSS framework)
    ├── types.ts                   # Shared TypeScript interfaces
    ├── api.ts                     # Typed fetch wrappers for both report API endpoints
    └── components/
        ├── FieldSelector.tsx      # Checkbox group with Select All + count badge
        └── ReportTable.tsx        # Sortable + paginated table with CSV export
```

---

## REST API Reference

Base URL: `http://localhost:3000`

---

### `POST /events` — Ingest a single event

**Request body:**

```json
{
  "source":     "web-app",
  "eventType":  "KYC_SUBMITTED",
  "customerId": "cust-001",
  "payload":    { "doc_type": "aadhaar", "verified": false }
}
```

| Field        | Type              | Required | Description                                        |
|--------------|-------------------|----------|----------------------------------------------------|
| `source`     | string            | Yes      | Which application fired the event                  |
| `eventType`  | string            | Yes      | Business event name (e.g., `LOAN_APPROVED`)        |
| `customerId` | string            | Yes      | ID of the customer this event belongs to           |
| `payload`    | JSON object       | No       | Any additional context; defaults to `{}`           |

**Response `201 Created`:**

```json
{
  "id": "b2d3e4f5-...",
  "message": "Event staged successfully"
}
```

**Example:**

```bash
curl -s -X POST http://localhost:3000/events \
  -H "Content-Type: application/json" \
  -d '{
    "source": "customer-app",
    "eventType": "KYC_SUBMITTED",
    "customerId": "cust-001",
    "payload": { "doc_type": "aadhaar" }
  }' | jq
```

---

### `POST /events/batch` — Ingest multiple events

**Request body:**

```json
{
  "events": [
    { "source": "web-app",       "eventType": "ACCOUNT_CREATED", "customerId": "cust-001" },
    { "source": "customer-app",  "eventType": "KYC_SUBMITTED",   "customerId": "cust-001" },
    { "source": "agent-app",     "eventType": "KYC_APPROVED",    "customerId": "cust-001" }
  ]
}
```

**Response `201 Created`:**

```json
{
  "staged": 3,
  "events": [
    { "id": "...", "customerId": "cust-001", "eventType": "ACCOUNT_CREATED" },
    { "id": "...", "customerId": "cust-001", "eventType": "KYC_SUBMITTED"   },
    { "id": "...", "customerId": "cust-001", "eventType": "KYC_APPROVED"    }
  ]
}
```

---

### `GET /events/state` — All customer states

Returns the current state of every tracked customer — one row per customer, showing their latest event.

**Response `200 OK`:**

```json
[
  {
    "customerId":    "cust-001",
    "currentState":  "KYC_APPROVED",
    "lastEventId":   "b2d3e4f5-...",
    "updatedAt":     "2026-03-14T06:30:00Z"
  },
  {
    "customerId":    "cust-002",
    "currentState":  "LOAN_DISBURSED",
    "lastEventId":   "c3e4f5a6-...",
    "updatedAt":     "2026-03-14T07:15:00Z"
  }
]
```

---

### `GET /events/state/{customerId}` — One customer's state

```bash
curl http://localhost:3000/events/state/cust-001
```

**Response `200 OK`:**

```json
{
  "customerId":   "cust-001",
  "currentState": "KYC_APPROVED",
  "lastEventId":  "b2d3e4f5-...",
  "updatedAt":    "2026-03-14T06:30:00Z"
}
```

Returns `404` if the customer ID is unknown.

---

### `GET /api/reports/fields` — List available report fields

Returns the field definitions the UI uses to build the field-selector. Call this to discover what values are valid in the `fields` array of `/api/reports/generate`.

**Response `200 OK`:**

```json
[
  { "key": "customerId", "label": "Customer ID",    "defaultSelected": true  },
  { "key": "eventType",  "label": "Event Type",     "defaultSelected": true  },
  { "key": "source",     "label": "Source",         "defaultSelected": true  },
  { "key": "createdAt",  "label": "Timestamp",      "defaultSelected": true  },
  { "key": "id",         "label": "Event ID",       "defaultSelected": false },
  { "key": "payload",    "label": "Payload (JSON)", "defaultSelected": false }
]
```

---

### `POST /api/reports/generate` — Dynamic report query

The core report-builder endpoint. Merges all flushed storage events with pending SQLite events, filters by date range, and returns only the requested fields.

**Request body:**

```json
{
  "fields":    ["customerId", "eventType", "source", "createdAt"],
  "startDate": "2026-03-01",
  "endDate":   "2026-03-14"
}
```

| Field       | Type          | Required | Description                                               |
|-------------|---------------|----------|-----------------------------------------------------------|
| `fields`    | string array  | Yes      | One or more field keys from `/api/reports/fields`         |
| `startDate` | string        | Yes      | Inclusive start date, format `YYYY-MM-DD`                 |
| `endDate`   | string        | Yes      | Inclusive end date, format `YYYY-MM-DD`                   |

**Response `200 OK`:**

```json
{
  "columns": ["customerId", "eventType", "source", "createdAt"],
  "rows": [
    {
      "customerId": "cust-001",
      "eventType":  "KYC_APPROVED",
      "source":     "agent-app",
      "createdAt":  "2026-03-14T06:30:00Z"
    }
  ],
  "total": 1
}
```

`columns` mirrors the `fields` request, preserving order. `rows` are sorted newest-first. `total` is the full match count before any client-side pagination.

**Example:**

```bash
curl -s -X POST http://localhost:3000/api/reports/generate \
  -H "Content-Type: application/json" \
  -d '{
    "fields":    ["customerId", "eventType", "source", "createdAt"],
    "startDate": "2026-03-01",
    "endDate":   "2026-03-14"
  }' | jq
```

---

## CLI Command Reference

All CLI commands share the same JAR and use `--spring.profiles.active=cli`.

---

### `flush` — Force-flush staging to storage

Runs the same logic as the scheduled flush cron job but immediately.

```bash
java -jar target/reporting-tool-1.0.0.jar --spring.profiles.active=cli flush
```

**Output:**
```
Flushed 42 events to: /absolute/path/to/storage/2026/03/14/<batch-uuid>.json
```

---

### `report <name>` — Generate a report

```bash
java -jar target/reporting-tool-1.0.0.jar --spring.profiles.active=cli \
  report <report-name> [options]
```

| Option                  | Description                                          |
|-------------------------|------------------------------------------------------|
| `-d, --date YYYY-MM-DD` | Target date for `daily-events` (default: yesterday)  |
| `-m, --month YYYY-MM`   | Target month for `monthly-summary` (default: last month) |
| `-c, --customer <id>`   | Filter by customer ID (`customer-journey`)           |
| `-s, --state <state>`   | Filter by current state (`customer-journey`)         |

**Examples:**

```bash
# Daily events for a specific date
java -jar target/reporting-tool-1.0.0.jar --spring.profiles.active=cli \
  report daily-events --date 2026-03-13

# Monthly summary for February 2026
java -jar target/reporting-tool-1.0.0.jar --spring.profiles.active=cli \
  report monthly-summary --month 2026-02

# Customer journey for all customers stuck at KYC_SUBMITTED
java -jar target/reporting-tool-1.0.0.jar --spring.profiles.active=cli \
  report customer-journey --state KYC_SUBMITTED

# Journey for a single customer
java -jar target/reporting-tool-1.0.0.jar --spring.profiles.active=cli \
  report customer-journey --customer cust-001
```

Reports are saved as JSON files under `./reports/<report-name>/<timestamp>.json`.

---

### `reports:list` — List available reports

```bash
java -jar target/reporting-tool-1.0.0.jar --spring.profiles.active=cli reports:list
```

**Output:**
```
Available reports:
  daily-events              Event counts grouped by type and source for a given day
  monthly-summary           Aggregated event statistics for a calendar month
  customer-journey          Per-customer event timeline and current application state
```

---

### `state [customerId]` — Show customer state(s)

```bash
# All customers
java -jar target/reporting-tool-1.0.0.jar --spring.profiles.active=cli state

# One customer
java -jar target/reporting-tool-1.0.0.jar --spring.profiles.active=cli state cust-001
```

---

### `status` — Show staging DB statistics

```bash
java -jar target/reporting-tool-1.0.0.jar --spring.profiles.active=cli status
```

**Output:**
```
Staging DB status
  Pending events (not yet flushed) : 17
  Tracked customers                 : 284
  Customer state distribution:
    ACCOUNT_CREATED                    45
    KYC_SUBMITTED                      62
    KYC_APPROVED                       99
    LOAN_DISBURSED                     78
```

---

## Cron Schedules

Spring uses a **6-field** cron format: `sec min hour dom month dow`

| Schedule         | Default expression | Meaning                          |
|------------------|--------------------|----------------------------------|
| Staging flush    | `0 */5 * * * *`    | Every 5 minutes                  |
| Daily reports    | `0 0 6 * * *`      | 06:00 every day                  |
| Monthly reports  | `0 0 6 1 * *`      | 06:00 on the 1st of every month  |

Override any schedule via environment variable (see [Configuration](#configuration)).

---

## Report Definitions

### `daily-events`

Counts all events for a given calendar day grouped by event type and source application.

**Output shape:**
```json
{
  "report":           "daily-events",
  "date":             "2026-03-13",
  "total_events":     320,
  "unique_customers": 185,
  "by_event_type": {
    "KYC_SUBMITTED":  64,
    "LOAN_APPROVED":  51
  },
  "by_source": {
    "web-app":       120,
    "customer-app":  110,
    "agent-app":      90
  }
}
```

---

### `monthly-summary`

Aggregated statistics for a full calendar month: totals, top-10 event types, daily trend, and source breakdown.

**Output shape:**
```json
{
  "report":             "monthly-summary",
  "month":              "2026-02",
  "total_events":       9840,
  "unique_customers":   1200,
  "active_days":        28,
  "top_10_event_types": [
    { "event_type": "KYC_SUBMITTED", "count": 1200 }
  ],
  "by_source": { "web-app": 3200 },
  "daily_trend": [
    { "date": "2026-02-01", "count": 340 }
  ]
}
```

---

### `customer-journey`

Full event timeline for every customer (or a filtered subset), plus their current state at the time the report is generated.

**Output shape:**
```json
{
  "report":          "customer-journey",
  "generated_at":    "2026-03-14T06:00:00Z",
  "total_customers": 1,
  "customers": [
    {
      "customer_id":   "cust-001",
      "current_state": "LOAN_APPROVED",
      "event_count":   4,
      "first_seen":    "2026-03-01T09:00:00Z",
      "last_seen":     "2026-03-13T14:30:00Z",
      "timeline": [
        { "timestamp": "2026-03-01T09:00:00Z", "event_type": "ACCOUNT_CREATED", "source": "web-app" },
        { "timestamp": "2026-03-02T10:15:00Z", "event_type": "KYC_SUBMITTED",   "source": "customer-app" },
        { "timestamp": "2026-03-05T11:00:00Z", "event_type": "KYC_APPROVED",    "source": "agent-app" },
        { "timestamp": "2026-03-13T14:30:00Z", "event_type": "LOAN_APPROVED",   "source": "agent-app" }
      ]
    }
  ]
}
```

---

## Adding a Custom Report

Implement the `ReportDefinition` interface and annotate the class with `@Component`. Spring auto-discovers it and registers it in `ReportEngine` at startup — no other changes required.

```java
package com.reportingtool.reports.definitions;

import com.reportingtool.db.model.StagedEvent;
import com.reportingtool.reports.ReportDefinition;
import org.springframework.stereotype.Component;

import java.time.YearMonth;
import java.time.ZoneOffset;
import java.util.*;
import java.util.stream.Collectors;

@Component
public class AgentPerformanceReport implements ReportDefinition {

    @Override
    public String name() { return "agent-performance"; }

    @Override
    public String description() { return "Monthly agent activity breakdown"; }

    @Override
    public Map<String, Object> generate(List<StagedEvent> events, Map<String, String> params) {
        String month = params.getOrDefault("month",
            YearMonth.now(ZoneOffset.UTC).minusMonths(1).toString());

        Map<String, Long> byAgent = events.stream()
            .filter(e -> e.source().equals("agent-app") && e.createdAt().startsWith(month))
            .collect(Collectors.groupingBy(StagedEvent::eventType, Collectors.counting()));

        return Map.of(
            "report",     "agent-performance",
            "month",      month,
            "by_action",  byAgent,
            "total",      byAgent.values().stream().mapToLong(Long::longValue).sum()
        );
    }
}
```

Once added, run:
```bash
java -jar target/reporting-tool-1.0.0.jar --spring.profiles.active=cli reports:list
# agent-performance now appears in the list

java -jar target/reporting-tool-1.0.0.jar --spring.profiles.active=cli \
  report agent-performance --month 2026-03
```

---

## Storage Backends

### Local (default)

Event batches are written as `<root>/YYYY/MM/DD/<batch-uuid>.json`. The `ReportEngine` reads all these files back when generating reports.

No additional setup is needed.

### AWS S3

1. Set `STORAGE_BACKEND=s3`, `S3_BUCKET=<your-bucket>`, and `S3_REGION=<region>`.
2. Ensure AWS credentials are available (environment variables, `~/.aws/credentials`, or IAM role).
3. The AWS SDK v2 is included in the JAR as an optional dependency — no extra installation needed.

> **Note:** `readAll()` is not supported for S3. The report engine will throw `UnsupportedOperationException` unless you provide a custom `StorageAdapter` that fetches objects from S3 (e.g., via AWS Athena or listing/downloading batch files).

---

## Postman Collection

A ready-to-use Postman collection is located at [`postman/ReportingTool.postman_collection.json`](postman/ReportingTool.postman_collection.json).

### Import steps

1. Open Postman → **Import** (top-left)
2. Drag in `postman/ReportingTool.postman_collection.json` or use **File → Upload Files**
3. The collection `Reporting Tool API` appears in your sidebar

### Set the base URL

The collection uses a `{{baseUrl}}` variable. Override it per-environment:

1. **Environments** (top-right) → **Add**
2. Name it `Local` (or `Dev`, `Staging`, etc.)
3. Add variable: `baseUrl` = `http://localhost:3000`
4. Select the environment from the dropdown before sending requests

| Environment | `baseUrl`                     |
|-------------|-------------------------------|
| Local dev   | `http://localhost:3000`       |
| Docker      | `http://localhost:8080`       |
| Staging     | `https://api-staging.example.com` |

### Requests included

**Events folder**

| Request | Method | Path |
|---------|--------|------|
| Health Check | `GET` | `/events/health` |
| Ingest Single Event | `POST` | `/events` |
| Ingest Batch Events | `POST` | `/events/batch` |
| Get All Customer States | `GET` | `/events/state` |
| Get State for One Customer | `GET` | `/events/state/:customerId` |

**Reports folder**

| Request | Method | Path |
|---------|--------|------|
| Get Available Fields | `GET` | `/api/reports/fields` |
| Generate Custom Report – Core Fields | `POST` | `/api/reports/generate` |
| Generate Custom Report – All Fields | `POST` | `/api/reports/generate` |
| Generate Custom Report – Single Day | `POST` | `/api/reports/generate` |

Each request includes a saved example response (both success and error cases) so you can use the collection as living API documentation even without the server running.

---

## Design Documents

- [HLD.md](HLD.md) — High Level Design (system context, component overview, data flow, infrastructure)
- [LLD.md](LLD.md) — Low Level Design (class diagrams, DB schema, API contracts, sequence diagrams, extension points)
