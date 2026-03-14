# High Level Design (HLD) — Reporting Tool

## 1. Problem Statement

In a multi-channel fintech platform (web application, customer mobile app, agent app), customers go through a series of business steps — account creation, KYC, loan application, disbursement, etc. The existing system stored raw transaction data but had **no concept of "current state"**.

Determining where a customer was in their journey required:
- Joining or querying up to 7 different tables.
- Writing complex, bespoke SQL for every management report.
- No single source of truth for "how many customers are stuck at KYC?".

This was slow, error-prone, and non-scalable as the number of business states grew.

---

## 2. Goals

| Goal | Description |
|------|-------------|
| Real-time state tracking | Know a customer's current state with a single DB query |
| Decoupled event ingestion | Any front-end (web, mobile, agent) fires events without knowing about the reporting layer |
| Durable event storage | Events must survive server restarts and be available for historical reporting |
| Plug-and-play | Drop the JAR into any existing application; add new report types without touching core code |
| Operational control | A CLI to manually trigger every part of the pipeline without code changes |

---

## 3. Non-Goals

- Real-time streaming analytics (Kafka, Spark) — out of scope for this version.
- Multi-tenant isolation at the data layer.
- Event schema versioning / backward compatibility.
- Authentication / authorisation on the HTTP API (assumed to run inside a private network or behind a gateway).

---

## 4. System Context

```
┌──────────────────────────────────────────────────────────────────────┐
│                         CLIENT APPLICATIONS                          │
│                                                                      │
│   ┌─────────────┐   ┌──────────────────┐   ┌──────────────────┐    │
│   │  Web App    │   │  Customer App    │   │   Agent App      │    │
│   └──────┬──────┘   └────────┬─────────┘   └────────┬─────────┘    │
│          │                   │                       │              │
└──────────┼───────────────────┼───────────────────────┼──────────────┘
           │   POST /events    │                       │
           └───────────────────┴───────────────────────┘
                               │
                               ▼
               ┌───────────────────────────────┐
               │       REPORTING TOOL           │
               │   (Spring Boot Service)        │
               │                               │
               │  ┌──────────────────────────┐ │
               │  │   Event Ingestion API    │ │
               │  └────────────┬─────────────┘ │
               │               │               │
               │  ┌────────────▼─────────────┐ │
               │  │   SQLite Staging DB      │ │
               │  └────────────┬─────────────┘ │
               │               │  (cron flush) │
               │  ┌────────────▼─────────────┐ │
               │  │   Storage Adapter        │ │
               │  └────────────┬─────────────┘ │
               │               │               │
               └───────────────┼───────────────┘
                               │
               ┌───────────────┴────────────────┐
               │                                │
     ┌─────────▼──────────┐        ┌────────────▼───────────┐
     │  Local Filesystem   │        │      AWS S3             │
     │  ./storage/         │        │  s3://bucket/events/   │
     └─────────┬──────────┘        └────────────┬───────────┘
               │                                │
               └────────────────┬───────────────┘
                                │ (readAll for reports)
                    ┌───────────▼────────────┐
                    │     Report Engine      │
                    │                        │
                    │  daily-events          │
                    │  monthly-summary       │
                    │  customer-journey      │
                    │  [custom reports...]   │
                    └───────────┬────────────┘
                                │
                    ┌───────────▼────────────┐
                    │  ./reports/<name>/     │
                    │  <timestamp>.json      │
                    └────────────────────────┘
```

Additionally, an **Operations team** can interact with the system via the Controller CLI:

```
Operations Team ──► CLI (flush / report / state / status)
                         │
                         └──► Same service layer as the web server
```

---

## 5. Component Overview

### 5.1 Event Ingestion API

- **Technology:** Spring Boot / Spring MVC REST controller.
- **Responsibility:** Validates incoming event payloads, assigns a UUID, persists to SQLite staging, and immediately upserts the `customer_state` table.
- **Endpoints:** `POST /events`, `POST /events/batch`, `GET /events/state`, `GET /events/state/{id}`.
- **Availability:** Designed to be fast and always available — writes only to a local SQLite file, no external dependencies in the critical path.

### 5.2 SQLite Staging DB

- **Technology:** SQLite via Spring JdbcTemplate + xerial/sqlite-jdbc driver.
- **Responsibility:** Temporary store for events between ingestion and cloud storage flush. Also holds the permanent `customer_state` table.
- **Why SQLite:** Zero-dependency, embedded, ACID-compliant. Appropriate for high-write, single-node ingestion at fintech micro-service scale. Can be swapped for Postgres/MySQL by changing the datasource config.

### 5.3 Staging Processor (Cron Job)

- **Technology:** Spring `@Scheduled`.
- **Responsibility:** On a configurable schedule, reads all un-flushed events, writes them as a single JSON batch to the storage backend, marks events for deletion, then deletes them. Records each flush attempt in an audit table.
- **Resilience:** If the write to storage fails, the batch is marked `error` in the audit table and events remain in staging for the next run.

### 5.4 Storage Adapters

Two implementations behind a common interface:

| Adapter | Use case | Notes |
|---------|----------|-------|
| `LocalStorageAdapter` | Development, single-server deployments | Writes JSON files; supports `readAll()` by walking the directory tree |
| `S3StorageAdapter` | Production, cloud deployments | Uploads JSON to S3; `readAll()` not supported (use Athena for large datasets) |

The correct adapter is selected at startup via `app.storage-backend` configuration.

### 5.5 Report Engine

- **Technology:** Spring service + `@Scheduled` for automatic runs.
- **Responsibility:** Maintains a registry of `ReportDefinition` beans. Runs reports on schedule or on demand, writing results as JSON files to a configurable output directory.
- **Extensibility:** Any new `@Component` implementing `ReportDefinition` is auto-discovered by Spring and registered in the engine — no core changes required.

### 5.6 Controller CLI

- **Technology:** Picocli 4.7 with Spring Boot integration (profile `cli`).
- **Responsibility:** Exposes every internal service operation as a command-line subcommand. Runs without starting the web server. Useful for one-off operations, scheduled jobs managed externally, and debugging.

---

## 6. Data Flow

### 6.1 Event Ingestion Flow

```
Client App
    │
    │  POST /events { source, eventType, customerId, payload }
    ▼
EventController
    │  validates request (Jakarta Validation)
    │  assigns UUID
    ▼
DatabaseClient.insertEvent()
    │
    ├──► INSERT INTO staged_events (id, source, event_type, customer_id, payload)
    │
    └──► UPSERT INTO customer_state (customer_id, current_state, last_event_id, updated_at)
    │
    ▼
HTTP 201 { id, message }
```

### 6.2 Staging Flush Flow (Cron / CLI)

```
@Scheduled trigger (or CLI flush command)
    │
    ▼
StagingProcessor.flush()
    │
    ├──► SELECT * FROM staged_events WHERE marked_delete = 0
    │
    ├──► StorageAdapter.write(dateKey/batchId, events)
    │         │
    │         ├── [local]  write ./storage/YYYY/MM/DD/<uuid>.json
    │         └── [s3]     PUT s3://bucket/events/YYYY/MM/DD/<uuid>.json
    │
    ├──► [on success]
    │       UPDATE staged_events SET marked_delete = 1 WHERE id IN (...)
    │       DELETE FROM staged_events WHERE marked_delete = 1
    │       UPDATE processed_batches SET status = 'success'
    │
    └──► [on failure]
            UPDATE processed_batches SET status = 'error'
            (events remain in staging for next run)
```

### 6.3 Report Generation Flow

```
@Scheduled trigger (or CLI report command)
    │
    ▼
ReportEngine.runReport(name, params)
    │
    ├──► Lookup ReportDefinition in registry
    │
    ├──► StorageAdapter.readAll()  ← reads all stored event batches
    │
    ├──► ReportDefinition.generate(events, params)
    │         │
    │         ├── filter events by date/month/customer
    │         └── aggregate and return Map<String, Object>
    │
    └──► Write JSON to ./reports/<name>/<timestamp>.json
```

---

## 7. Key Design Decisions

### 7.1 SQLite for staging

SQLite provides atomic writes, WAL mode for concurrent reads, and zero infrastructure dependency. For a service that writes many small events and flushes them in bulk, SQLite is significantly simpler to operate than a separate database server. If throughput grows beyond SQLite's limits (~10k writes/sec), the `DatabaseClient` can be re-backed with a connection pool to Postgres or MySQL with no changes to other layers.

### 7.2 Event-then-upsert pattern for customer state

Every `insertEvent()` call does two things atomically (within the same SQLite transaction): inserts the raw event and upserts `customer_state`. This means the state table is always consistent with the staging table — there is no separate job or eventual consistency lag. Querying a customer's current state is always a single primary-key lookup.

### 7.3 Two-phase delete (mark → delete)

Events are not deleted immediately after they are written to storage. They are first `marked_delete = 1`, and only deleted after the storage write is confirmed successful. This prevents data loss if the process crashes between writing to storage and deleting from SQLite.

### 7.4 Interface-based storage and reports for plug-and-play extensibility

Both `StorageAdapter` and `ReportDefinition` are interfaces. Adding a new storage backend (e.g., Azure Blob Storage) or a new report type requires only implementing the interface and registering a Spring bean. The core service code is closed for modification, open for extension.

### 7.5 Dual-mode JAR (web / CLI)

Using Spring profiles to switch between web and CLI mode means operations teams have a single artifact to deploy and operate. There is no separate CLI tool to maintain — the same business logic (flush, generate report) is reachable from both the API and the command line.

---

## 8. Scalability Considerations

| Concern | Current approach | Path to scale |
|---------|-----------------|---------------|
| Event write throughput | SQLite + WAL mode (~5k writes/sec) | Switch datasource to Postgres/MySQL connection pool |
| Storage throughput | Single-threaded flush every N minutes | Partition by source or date; run multiple processors |
| Report generation | Reads all stored files in-process | Move to S3 + AWS Athena/Glue for serverless SQL on large datasets |
| High availability | Single-node | Put behind a load balancer; use a shared external DB |
| API security | None (assumed private network) | Add Spring Security / JWT token validation |

---

## 9. Infrastructure Diagram (Production with S3)

```
                         ┌─────────────────────────────────────┐
Internet / Internal      │          Private Network / VPC       │
                         │                                      │
  [Web App]  ───────────►│  ┌────────────────────────────────┐ │
  [Mobile]   ───────────►│  │    Reporting Tool (EC2 / ECS)  │ │
  [Agent]    ───────────►│  │                                │ │
                         │  │  Spring Boot JAR               │ │
                         │  │  :3000                         │ │
                         │  │                                │ │
                         │  │  staging.db (EBS volume)       │ │
                         │  └────────────────┬───────────────┘ │
                         │                   │                  │
                         │       ┌───────────▼────────────┐    │
                         │       │    AWS S3 Bucket        │    │
                         │       │  events/YYYY/MM/DD/     │    │
                         │       └───────────┬────────────┘    │
                         │                   │                  │
                         │       ┌───────────▼────────────┐    │
                         │       │    Reports Output       │    │
                         │       │  (S3 or EFS mount)      │    │
                         │       └────────────────────────┘    │
                         └─────────────────────────────────────┘

  Operations Team ───► SSH / CLI on EC2 ───► JAR --spring.profiles.active=cli <cmd>
```
