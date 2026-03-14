# Low Level Design (LLD) — Reporting Tool

> **Revision history**
> | Version | Change |
> |---------|--------|
> | 1.0 | Initial design — SQLite staging, local/S3 storage, CLI |
> | 1.1 | Added React UI, dynamic report builder API (`CustomReportController`) |
> | 1.2 | Introduced `StagingStore` abstraction; added `RedisStagingStore` as an alternative to `SqliteStagingStore`; split `DatabaseClient.insertEvent` into `insertStagedEvent` + `upsertCustomerState` |

---

## 1. Package Structure

```
com.reportingtool
│
├── ReportingToolApplication          # @SpringBootApplication entry point
│
├── config
│   ├── AppProperties                 # @ConfigurationProperties — all app.* settings
│   └── WebConfig                     # @Configuration — CORS (allows Vite dev server)
│
├── db
│   ├── DatabaseClient                # @Repository — SQLite via JdbcTemplate
│   │                                 #   customer_state + processed_batches only
│   └── model
│       ├── StagedEvent               # Java record (immutable event DTO)
│       └── CustomerState             # Java record (current state per customer)
│
├── api
│   ├── EventController               # @RestController — /events endpoints
│   ├── CustomReportController        # @RestController — /api/reports endpoints
│   └── dto
│       ├── EventRequest              # @RequestBody for POST /events
│       ├── BatchEventRequest         # @RequestBody for POST /events/batch
│       ├── ReportQueryRequest        # @RequestBody for POST /api/reports/generate
│       └── ReportQueryResponse       # Response DTO — columns + rows + total
│
├── staging
│   ├── StagingStore                  # Interface — insertEvent, getPendingEvents,
│   │                                 #             removeEvents, getPendingEventCount
│   ├── SqliteStagingStore            # @Service @ConditionalOnProperty(sqlite) default
│   ├── RedisStagingStore             # @Service @ConditionalOnProperty(redis)
│   ├── StagingProcessor              # @Service — flush pipeline + @Scheduled
│   └── storage
│       ├── StorageAdapter            # Interface — write(), readAll()
│       ├── LocalStorageAdapter       # Writes JSON batch files to local disk
│       ├── S3StorageAdapter          # Uploads JSON batches to AWS S3
│       └── StorageAdapterFactory     # @Configuration — @Bean factory
│
├── reports
│   ├── ReportDefinition              # Interface — name(), description(), generate()
│   ├── ReportEngine                  # @Service — registry, runner, @Scheduled
│   └── definitions
│       ├── DailyEventsReport         # @Component
│       ├── MonthlySummaryReport      # @Component
│       └── CustomerJourneyReport     # @Component
│
└── cli
    ├── CliRunner                     # @Component @Profile("cli") ApplicationRunner
    └── commands
        ├── FlushCommand              # @Component Picocli @Command
        ├── ReportCommand             # @Component Picocli @Command
        ├── ReportsListCommand        # @Component Picocli @Command
        ├── StateCommand              # @Component Picocli @Command
        └── StatusCommand             # @Component Picocli @Command
```

---

## 2. Class Diagrams

### 2.1 Core Domain Models

```
┌─────────────────────────────────────────┐
│  StagedEvent  (record)                  │
├─────────────────────────────────────────┤
│ + id           : String  (UUID)         │
│ + source       : String                 │
│ + eventType    : String                 │
│ + customerId   : String                 │
│ + payload      : String  (JSON blob)    │
│ + createdAt    : String  (ISO-8601 UTC) │
│ + markedDelete : int     (SQLite only;  │
│                           always 0 for  │
│                           Redis events) │
└─────────────────────────────────────────┘

┌─────────────────────────────────────────┐
│  CustomerState  (record)                │
├─────────────────────────────────────────┤
│ + customerId   : String                 │
│ + currentState : String  (last eventType seen) │
│ + lastEventId  : String  (soft FK → event id)  │
│ + updatedAt    : String  (ISO-8601 UTC) │
└─────────────────────────────────────────┘
```

---

### 2.2 Staging Store Abstraction

The staging layer is hidden behind `StagingStore`. The active implementation is chosen at startup via `app.staging-backend`.

```
«interface»
┌──────────────────────────────────────────────────────┐
│  StagingStore                                        │
├──────────────────────────────────────────────────────┤
│ + insertEvent(id, source, eventType,                 │
│               customerId, payload) : void            │
│ + getPendingEvents()               : List<StagedEvent>│
│ + removeEvents(ids: List<String>)  : void            │
│ + getPendingEventCount()           : int             │
└──────────────────────┬───────────────────────────────┘
                       │  implements
          ┌────────────┴────────────┐
          │                         │
┌─────────▼──────────────┐  ┌──────▼──────────────────────┐
│  SqliteStagingStore    │  │  RedisStagingStore           │
│  @ConditionalOn        │  │  @ConditionalOn              │
│  (sqlite, default)     │  │  (redis)                     │
├────────────────────────┤  ├─────────────────────────────┤
│ - db: DatabaseClient   │  │ - redis: StringRedisTemplate │
├────────────────────────┤  ├─────────────────────────────┤
│ insertEvent()          │  │ insertEvent()                │
│   → db.insertStagedEvent│  │   → XADD staging:events     │
│                        │  │   → HSET staging:id-index    │
│ getPendingEvents()     │  │ getPendingEvents()           │
│   → db.getPendingEvents │  │   → XRANGE staging:events   │
│                        │  │                              │
│ removeEvents()         │  │ removeEvents()               │
│   → db.markForDeletion  │  │   → HMGET staging:id-index  │
│   → db.deleteFlagged   │  │   → XDEL staging:events      │
│                        │  │   → HDEL staging:id-index    │
│ getPendingEventCount() │  │ getPendingEventCount()       │
│   → db.getPendingCount  │  │   → XLEN staging:events      │
└────────────────────────┘  └─────────────────────────────┘
```

---

### 2.3 Database Layer

```
┌──────────────────────────────────────────────────────────────────────┐
│  DatabaseClient   (@Repository)                                      │
│                                                                      │
│  Owns: customer_state table + processed_batches audit log.           │
│  Does NOT own the staging event queue — that belongs to StagingStore.│
├──────────────────────────────────────────────────────────────────────┤
│ - jdbc: JdbcTemplate                                                 │
├──────────────────────────────────────────────────────────────────────┤
│ + initSchema()   @PostConstruct                                      │
│                                                                      │
│ // Staging helpers (used only by SqliteStagingStore)                 │
│ + insertStagedEvent(id, source, eventType, customerId, payload): void│
│ + getPendingEvents()                 : List<StagedEvent>             │
│ + markForDeletion(ids: List<String>) : void                          │
│ + deleteFlagged()                    : int                           │
│ + getPendingEventCount()             : int                           │
│                                                                      │
│ // Customer state (used by EventController, StateCommand)            │
│ + upsertCustomerState(customerId, eventType, eventId) : void         │
│ + getCustomerState(customerId)       : CustomerState | null          │
│ + getAllCustomerStates()             : List<CustomerState>           │
│                                                                      │
│ // Batch audit (used by StagingProcessor)                            │
│ + insertBatch(batchId, count, storageKey, startedAt) : void          │
│ + updateBatchStatus(batchId, status, finishedAt)     : void          │
└──────────────────────────────────────────────────────────────────────┘

Key design decision:
  insertStagedEvent() and upsertCustomerState() are now SEPARATE calls.
  EventController calls both explicitly, so they work regardless of whether
  the staging queue is SQLite or Redis.
```

---

### 2.4 Storage Layer

```
«interface»
┌──────────────────────────────────────────────┐
│  StorageAdapter                              │
├──────────────────────────────────────────────┤
│ + write(key: String,                         │
│         events: List<StagedEvent>): String   │
│ + readAll(): List<StagedEvent>               │
└──────────────────┬───────────────────────────┘
                   │ implements
       ┌───────────┴───────────┐
       │                       │
┌──────▼──────────────┐  ┌─────▼──────────────────┐
│ LocalStorageAdapter │  │ S3StorageAdapter        │
├─────────────────────┤  ├─────────────────────────┤
│ - root: Path        │  │ - bucket: String        │
│ - objectMapper      │  │ - prefix: String        │
├─────────────────────┤  │ - s3: S3Client          │
│ + write(...)        │  │ - objectMapper          │
│   writes to         │  ├─────────────────────────┤
│   root/yyyy/MM/dd/  │  │ + write(...)            │
│   <batchId>.json    │  │   PutObjectRequest → S3 │
│ + readAll()         │  │ + readAll()             │
│   walks root dir    │  │   throws Unsupported    │
└─────────────────────┘  └─────────────────────────┘

StorageAdapterFactory  (@Configuration)
  └── @Bean storageAdapter(AppProperties, ObjectMapper)
        └── switch (app.storage-backend)
              "s3"    → new S3StorageAdapter(...)
              default → new LocalStorageAdapter(...)
```

---

### 2.5 Report Layer

```
«interface»
┌────────────────────────────────────────────────────────────────┐
│  ReportDefinition                                              │
├────────────────────────────────────────────────────────────────┤
│ + name()        : String                                       │
│ + description() : String                                       │
│ + generate(events: List<StagedEvent>,                          │
│            params: Map<String,String>): Map<String,Object>     │
└──────────────────────┬─────────────────────────────────────────┘
                       │ implements
        ┌──────────────┼─────────────────┐
        │              │                 │
┌───────▼──────┐ ┌─────▼──────────┐ ┌───▼──────────────────┐
│ DailyEvents  │ │ MonthlySummary │ │ CustomerJourney      │
│ Report       │ │ Report         │ │ Report               │
│ @Component   │ │ @Component     │ │ @Component           │
└──────────────┘ └────────────────┘ └──────────────────────┘
      ... and any user-defined @Component implementations

┌──────────────────────────────────────────────────────────────────┐
│  ReportEngine   (@Service)                                       │
├──────────────────────────────────────────────────────────────────┤
│ - registry    : Map<String, ReportDefinition>                    │
│ - storage     : StorageAdapter                                   │
│ - props       : AppProperties                                    │
│ - objectMapper: ObjectMapper                                     │
├──────────────────────────────────────────────────────────────────┤
│ + ReportEngine(List<ReportDefinition>, ...)  ← auto-wires all   │
│ + listReports()                      : List<Map<String,String>>  │
│ + runReport(name, params)            : String  (output path)     │
│ + runDailyReports()  @Scheduled(cron="${app.cron.daily-report}") │
│ + runMonthlyReports()@Scheduled(cron="${app.cron.monthly-report}")│
└──────────────────────────────────────────────────────────────────┘
```

---

### 2.6 Staging Processor

```
┌──────────────────────────────────────────────────────────────────┐
│  StagingProcessor   (@Service)                                   │
├──────────────────────────────────────────────────────────────────┤
│ - stagingStore : StagingStore     ← abstract (SQLite OR Redis)   │
│ - db           : DatabaseClient   ← batch audit log only         │
│ - storage      : StorageAdapter   ← local files or S3            │
├──────────────────────────────────────────────────────────────────┤
│ + flush() : FlushResult                                          │
│     @Scheduled(cron="${app.cron.staging}")                       │
│                                                                  │
│ record FlushResult(flushed: int, storageKey: String)             │
└──────────────────────────────────────────────────────────────────┘

Flush flow:
  stagingStore.getPendingEvents()
    → storage.write(key, events)
      → stagingStore.removeEvents(ids)   ← single atomic call
        → db.updateBatchStatus("success")
```

---

### 2.7 API Layer

```
┌──────────────────────────────────────────────────────────────────┐
│  EventController                                                 │
│  @RestController  @RequestMapping("/events")                     │
├──────────────────────────────────────────────────────────────────┤
│ - stagingStore : StagingStore   ← write to queue                 │
│ - db           : DatabaseClient ← upsert customer_state          │
│ - objectMapper : ObjectMapper                                    │
├──────────────────────────────────────────────────────────────────┤
│ POST   /             ingestEvent(EventRequest)                   │
│ POST   /batch        ingestBatch(BatchEventRequest)              │
│ GET    /state        getAllStates()                              │
│ GET    /state/{id}   getState(customerId)                        │
│ GET    /health       health()                                    │
└──────────────────────────────────────────────────────────────────┘

EventRequest (record)
  @NotBlank source
  @NotBlank eventType
  @NotBlank customerId
  Map<String,Object> payload   (nullable, defaults to {})

BatchEventRequest (record)
  @NotEmpty List<@Valid EventRequest> events

─────────────────────────────────────────────────────────────────────

┌──────────────────────────────────────────────────────────────────┐
│  CustomReportController                                          │
│  @RestController  @RequestMapping("/api/reports")                │
├──────────────────────────────────────────────────────────────────┤
│ - storage     : StorageAdapter   ← reads flushed event files     │
│ - stagingStore: StagingStore     ← reads pending (not-yet-flushed)│
│ - db          : DatabaseClient   ← (reserved for future joins)   │
├──────────────────────────────────────────────────────────────────┤
│ GET  /fields     availableFields()    → List<Map<String,Object>> │
│ POST /generate   generate(Request)   → ReportQueryResponse       │
└──────────────────────────────────────────────────────────────────┘

ReportQueryRequest (record)
  @NotEmpty List<String> fields      — field keys to project
  @NotBlank String startDate         — YYYY-MM-DD inclusive
  @NotBlank String endDate           — YYYY-MM-DD inclusive

ReportQueryResponse (record)
  List<String>              columns  — mirrors fields[] from request
  List<Map<String,Object>>  rows     — projected + sorted newest-first
  int                       total    — count of matched rows

Available field keys: id, source, eventType, customerId, payload, createdAt
```

---

### 2.8 CLI Layer

```
CliRunner  (@Component @Profile("cli") implements ApplicationRunner)
  └── run(ApplicationArguments)
        └── CommandLine(RootCommand, factory)
              .addSubcommand(FlushCommand)      → StagingProcessor.flush()
              .addSubcommand(ReportCommand)     → ReportEngine.runReport()
              .addSubcommand(ReportsListCommand)→ ReportEngine.listReports()
              .addSubcommand(StateCommand)      → DatabaseClient.getCustomerState()
              .addSubcommand(StatusCommand)     → StagingStore.getPendingEventCount()
                                                  DatabaseClient.getAllCustomerStates()
              .execute(sourceArgs)

Each command: @Component, @Command, implements Runnable, constructor-injected deps.
```

---

## 3. Database Schema

### 3.1 SQLite Tables

These three tables exist regardless of which staging backend is active. `staged_events` is only populated when `app.staging-backend=sqlite`.

```sql
-- Raw events waiting to be flushed (SQLite staging backend only)
CREATE TABLE IF NOT EXISTS staged_events (
    id            TEXT    PRIMARY KEY,
    source        TEXT    NOT NULL,
    event_type    TEXT    NOT NULL,
    customer_id   TEXT    NOT NULL,
    payload       TEXT    NOT NULL,          -- Arbitrary JSON blob
    created_at    TEXT    NOT NULL
                  DEFAULT (strftime('%Y-%m-%dT%H:%M:%fZ','now')),
    marked_delete INTEGER NOT NULL DEFAULT 0 -- 0=pending, 1=delete-on-next-sweep
);

CREATE INDEX IF NOT EXISTS idx_staged_customer ON staged_events (customer_id);
CREATE INDEX IF NOT EXISTS idx_staged_marked   ON staged_events (marked_delete);

-- Permanent audit log of every flush run (always written, both backends)
CREATE TABLE IF NOT EXISTS processed_batches (
    id          INTEGER PRIMARY KEY AUTOINCREMENT,
    batch_id    TEXT    NOT NULL,
    event_count INTEGER NOT NULL,
    storage_key TEXT    NOT NULL,    -- local path or "s3://bucket/prefix/key"
    started_at  TEXT    NOT NULL,
    finished_at TEXT,
    status      TEXT    NOT NULL DEFAULT 'pending'  -- pending | success | error
);

-- One row per customer — always reflects their latest known state
-- (always written via DatabaseClient.upsertCustomerState, both backends)
CREATE TABLE IF NOT EXISTS customer_state (
    customer_id   TEXT PRIMARY KEY,
    current_state TEXT NOT NULL,    -- last event_type seen for this customer
    last_event_id TEXT NOT NULL,    -- soft FK → event id
    updated_at    TEXT NOT NULL
);
```

### 3.2 Entity Relationships (SQLite)

```
staged_events (1) ─────── (1) customer_state
  id  ◄──────────────────── last_event_id   (soft FK)
  customer_id ────────────  customer_id

staged_events (N) ─────── (1) processed_batches
  (grouped by flush batch — no hard FK stored in rows)
```

---

### 3.3 Redis Data Structures

Active when `app.staging-backend=redis`. All keys are prefixed for easy pattern matching and eviction.

```
Key: staging:events
Type: Stream
Purpose: Ordered staging queue — one entry per staged event.

  Entry fields:
    id          (String)  Our UUID — returned to the API caller
    source      (String)  e.g. "web-app"
    eventType   (String)  e.g. "KYC_SUBMITTED"
    customerId  (String)  e.g. "cust-001"
    payload     (String)  JSON blob
    createdAt   (String)  ISO-8601 UTC timestamp

  Commands used:
    XADD  staging:events * <fields>    → insertEvent()
    XRANGE staging:events - +          → getPendingEvents()  (oldest first)
    XDEL  staging:events <entry-id>... → removeEvents()
    XLEN  staging:events               → getPendingEventCount()

─────────────────────────────────────────────────────────

Key: staging:id-index
Type: Hash
Purpose: Map our UUID → Redis stream entry ID.
         Needed because XDEL requires the Redis-internal entry ID
         (e.g. "1706000000000-0"), not our domain UUID.

  Field: our UUID
  Value: Redis stream entry ID string

  Commands used:
    HSET  staging:id-index <uuid> <streamEntryId>  → insertEvent()
    HMGET staging:id-index <uuid>...               → removeEvents() lookup
    HDEL  staging:id-index <uuid>...               → removeEvents() cleanup
```

**Persistence note:** Redis is memory-first. Add the following to `redis.conf` to prevent event loss on restart:
```
appendonly yes
appendfsync everysec   # balance between durability and performance
```

---

## 4. API Contracts

### `POST /events`

**Request:**
```json
{
  "source":     "string (required)",
  "eventType":  "string (required)",
  "customerId": "string (required)",
  "payload":    { "any": "json" }
}
```

**Success `201`:**
```json
{ "id": "<uuid>", "message": "Event staged successfully" }
```

**Validation error `400`:**
```json
{ "status": 400, "error": "Bad Request", "message": "eventType must not be blank" }
```

---

### `POST /events/batch`

**Request:**
```json
{ "events": [ { "source": "...", "eventType": "...", "customerId": "..." } ] }
```

**Success `201`:**
```json
{
  "staged": 3,
  "events": [ { "id": "<uuid>", "customerId": "...", "eventType": "..." } ]
}
```

---

### `GET /events/state`

**Success `200`:**
```json
[
  {
    "customerId":   "cust-001",
    "currentState": "KYC_APPROVED",
    "lastEventId":  "<uuid>",
    "updatedAt":    "2026-03-14T06:30:00Z"
  }
]
```

---

### `GET /events/state/{customerId}`

**`200`** Single `CustomerState` object (same shape as above item).
**`404`** Empty body — customer has never been seen.

---

### `GET /api/reports/fields`

Returns the ordered list of selectable field definitions used by the report-builder UI.

**`200`:**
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

### `POST /api/reports/generate`

**Request:**
```json
{
  "fields":    ["customerId", "eventType", "source", "createdAt"],
  "startDate": "2026-03-01",
  "endDate":   "2026-03-14"
}
```

| Field | Type | Required | Description |
|-------|------|----------|-------------|
| `fields` | string[] | Yes | Field keys from `/api/reports/fields`; min 1 |
| `startDate` | string | Yes | Inclusive start — `YYYY-MM-DD` |
| `endDate` | string | Yes | Inclusive end — `YYYY-MM-DD` |

**`200`:**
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

`rows` are sorted newest `createdAt` first before being returned. Client-side sorting in the UI then re-sorts by any selected column.

**`400`:** `{ "message": "At least one field must be selected" }`

---

## 5. Sequence Diagrams

### 5.1 Event Ingestion — SQLite Backend (Happy Path)

```
Client         EventController    SqliteStagingStore  DatabaseClient     SQLite
  │                   │                   │                  │              │
  │ POST /events      │                   │                  │              │
  │──────────────────►│                   │                  │              │
  │                   │ validate()        │                  │              │
  │                   │ UUID.randomUUID() │                  │              │
  │                   │ stagingStore      │                  │              │
  │                   │ .insertEvent()   ►│                  │              │
  │                   │                   │ db.insertStagedEvent()          │
  │                   │                   │─────────────────►│              │
  │                   │                   │                  │ INSERT        │
  │                   │                   │                  │ staged_events │
  │                   │                   │                  │─────────────►│
  │                   │                   │◄─────────────────│◄─────────────│
  │                   │ db.upsertCustomerState()             │              │
  │                   │─────────────────────────────────────►│              │
  │                   │                   │                  │ UPSERT        │
  │                   │                   │                  │ customer_state│
  │                   │                   │                  │─────────────►│
  │                   │◄─────────────────────────────────────│◄─────────────│
  │ 201 { id }        │                   │                  │              │
  │◄──────────────────│                   │                  │              │
```

### 5.2 Event Ingestion — Redis Backend (Happy Path)

```
Client         EventController    RedisStagingStore   DatabaseClient    Redis    SQLite
  │                   │                   │                  │            │         │
  │ POST /events      │                   │                  │            │         │
  │──────────────────►│                   │                  │            │         │
  │                   │ validate()        │                  │            │         │
  │                   │ UUID.randomUUID() │                  │            │         │
  │                   │ stagingStore      │                  │            │         │
  │                   │ .insertEvent()   ►│                  │            │         │
  │                   │                   │ XADD staging:events           │         │
  │                   │                   │──────────────────────────────►│         │
  │                   │                   │◄── streamEntryId ─────────────│         │
  │                   │                   │ HSET staging:id-index         │         │
  │                   │                   │──────────────────────────────►│         │
  │                   │                   │◄──────────────────────────────│         │
  │                   │◄──────────────────│                  │            │         │
  │                   │ db.upsertCustomerState()             │            │         │
  │                   │─────────────────────────────────────►│            │         │
  │                   │                   │                  │ UPSERT     │         │
  │                   │                   │                  │ customer_  │         │
  │                   │                   │                  │ state      │         │
  │                   │                   │                  │────────────────────►│
  │                   │◄─────────────────────────────────────│◄────────────────────│
  │ 201 { id }        │                   │                  │            │         │
  │◄──────────────────│                   │                  │            │         │

Note: staging goes to Redis; customer_state always goes to SQLite.
```

### 5.3 Staging Flush — Redis Backend (Happy Path)

```
@Scheduled / CLI  StagingProcessor  RedisStagingStore  DatabaseClient  StorageAdapter  Redis   SQLite
       │                  │                 │                 │               │           │        │
       │ flush()          │                 │                 │               │           │        │
       │─────────────────►│                 │                 │               │           │        │
       │                  │ getPendingEvents()                │               │           │        │
       │                  │────────────────►│                 │               │           │        │
       │                  │                 │ XRANGE staging:events - +       │           │        │
       │                  │                 │──────────────────────────────────────────►│          │
       │                  │                 │◄─────────────────────────────────────────│          │
       │                  │◄────────────────│ List<StagedEvent>               │           │        │
       │                  │                 │                 │               │           │        │
       │                  │ db.insertBatch()│                 │               │           │        │
       │                  │─────────────────────────────────►│               │           │        │
       │                  │                 │                 │─────────────────────────────────►│ │
       │                  │                 │                 │               │           │        │
       │                  │ storage.write(key, events)        │               │           │        │
       │                  │────────────────────────────────────────────────►│            │        │
       │                  │                 │                 │   write file or S3 PUT    │        │
       │                  │◄───────────────────────────────────────────────│             │        │
       │                  │                 │                 │               │           │        │
       │                  │ removeEvents(ids)                 │               │           │        │
       │                  │────────────────►│                 │               │           │        │
       │                  │                 │ HMGET staging:id-index → entry IDs          │        │
       │                  │                 │──────────────────────────────────────────►│          │
       │                  │                 │◄─────────────────────────────────────────│          │
       │                  │                 │ XDEL staging:events <entryId>...           │        │
       │                  │                 │──────────────────────────────────────────►│          │
       │                  │                 │ HDEL staging:id-index <uuid>...            │        │
       │                  │                 │──────────────────────────────────────────►│          │
       │                  │◄────────────────│                 │               │           │        │
       │                  │                 │                 │               │           │        │
       │                  │ db.updateBatchStatus("success")  │               │           │        │
       │                  │─────────────────────────────────►│─────────────────────────────────►│ │
       │◄─────────────────│ FlushResult(n, storageKey)        │               │           │        │
```

### 5.4 Dynamic Report Generation (UI → API)

```
React UI       CustomReportController   StorageAdapter    StagingStore
    │                     │                   │                │
    │ POST /api/reports   │                   │                │
    │ /generate           │                   │                │
    │────────────────────►│                   │                │
    │                     │ validate request  │                │
    │                     │                   │                │
    │                     │ storage.readAll() │                │
    │                     │──────────────────►│                │
    │                     │◄──────────────────│ flushed events │
    │                     │                   │                │
    │                     │ stagingStore.getPendingEvents()    │
    │                     │───────────────────────────────────►│
    │                     │◄───────────────────────────────────│
    │                     │                   │  pending events│
    │                     │                   │                │
    │                     │ deduplicate by id │                │
    │                     │ filter by date range               │
    │                     │ sort newest-first │                │
    │                     │ project fields[]  │                │
    │                     │                   │                │
    │ 200 { columns,      │                   │                │
    │       rows, total } │                   │                │
    │◄────────────────────│                   │                │
```

### 5.5 Report Engine (Scheduled / CLI)

```
@Scheduled / CLI    ReportEngine        StorageAdapter      ReportDefinition
       │                  │                   │                    │
       │ runReport(name)  │                   │                    │
       │─────────────────►│                   │                    │
       │                  │ registry.get(name)│                    │
       │                  │ storage.readAll() │                    │
       │                  │──────────────────►│                    │
       │                  │◄──────────────────│ List<StagedEvent>  │
       │                  │ def.generate(events, params)           │
       │                  │───────────────────────────────────────►│
       │                  │◄───────────────────────────────────────│
       │                  │ write to ./reports/<name>/<ts>.json    │
       │◄─────────────────│ return filePath                        │
```

---

## 6. Configuration Properties Reference

```
AppProperties  (prefix: app)
│
├── stagingBackend    : String  "sqlite" (default) | "redis"
│                                → selects SqliteStagingStore or RedisStagingStore
├── storageBackend    : String  "local" (default) | "s3"
│                                → selects LocalStorageAdapter or S3StorageAdapter
├── localStoragePath  : String  root dir for local storage files
├── s3Bucket          : String  S3 bucket name
├── s3Region          : String  AWS region (default: us-east-1)
├── s3Prefix          : String  key prefix inside bucket (default: events/)
├── reportsOutputPath : String  output dir for report JSON files
│
└── cron              : Cron
    ├── staging       : String  Spring 6-field cron for flush job
    │                           default: "0 */5 * * * *"  (every 5 min)
    ├── dailyReport   : String  default: "0 0 6 * * *"    (06:00 daily)
    └── monthlyReport : String  default: "0 0 6 1 * *"    (06:00, 1st of month)

Redis properties  (Spring namespace: spring.data.redis)
  host      : REDIS_HOST     default: localhost
  port      : REDIS_PORT     default: 6379
  password  : REDIS_PASSWORD default: (empty)
```

---

## 7. Error Handling

| Scenario | Handling |
|----------|----------|
| Invalid event body (missing required field) | Spring Validation → `MethodArgumentNotValidException` → `400 Bad Request` with field-level message |
| `POST /api/reports/generate` with empty `fields` | Jakarta `@NotEmpty` → `400 Bad Request` — "At least one field must be selected" |
| Customer not found — `GET /state/{id}` | `EventController` returns `404 Not Found` (empty body) |
| Storage write fails during flush | `StagingProcessor` catches `IOException`, records batch as `error`, re-throws. Events remain in staging and are retried on the next scheduled run. |
| Unknown field key in report request | `CustomReportController.projectFields()` logs a warning and skips the unknown key; response still returns valid rows without the unknown column |
| Redis connection unavailable at startup (redis backend selected) | `StringRedisTemplate` autowiring fails → Spring Boot startup error with a clear message. The operator must start Redis before the application. |
| Redis connection lost at runtime | `RedisStagingStore` methods propagate `RedisConnectionFailureException` up through `EventController` → Spring returns `500 Internal Server Error`. Events are not lost (the write was never confirmed). |
| `readAll()` called on `S3StorageAdapter` | Throws `UnsupportedOperationException` — callers in `CustomReportController` catch and log a warning, returning only pending events |
| Unknown report name in `ReportEngine.runReport()` | Throws `IllegalArgumentException` listing valid report names |
| CLI command exits with non-zero | `CliRunner` returns Picocli exit code via `ExitCodeGenerator`; Spring Boot calls `System.exit()` accordingly |

---

## 8. Extension Points

### 8.1 Add a new report type

Implement `ReportDefinition`, annotate with `@Component`. Spring auto-discovers it and `ReportEngine` receives it in its constructor-injected `List<ReportDefinition>` — no other changes needed.

```java
@Component
public class AgentPerformanceReport implements ReportDefinition {
    @Override public String name()        { return "agent-performance"; }
    @Override public String description() { return "Monthly agent activity breakdown"; }
    @Override public Map<String,Object> generate(
            List<StagedEvent> events, Map<String,String> params) {
        // filter, aggregate, return
    }
}
```

---

### 8.2 Add a new cloud storage backend

Implement `StorageAdapter`, then add a new case in `StorageAdapterFactory`:

```java
public class AzureBlobStorageAdapter implements StorageAdapter {
    @Override public String write(String key, List<StagedEvent> events) throws IOException { ... }
    @Override public List<StagedEvent> readAll() throws IOException { ... }
}

// In StorageAdapterFactory @Bean:
case "azure" -> new AzureBlobStorageAdapter(...);
```

---

### 8.3 Add a new staging backend

Implement `StagingStore` and annotate it so Spring activates it for the desired property value:

```java
@Service
@ConditionalOnProperty(name = "app.staging-backend", havingValue = "kafka")
public class KafkaStagingStore implements StagingStore {
    @Override public void insertEvent(...) { producer.send(...); }
    @Override public List<StagedEvent> getPendingEvents() { return consumer.poll(...); }
    @Override public void removeEvents(List<String> ids) { consumer.commitSync(); }
    @Override public int getPendingEventCount() { return (int) lag; }
}
```

No changes to `StagingProcessor`, `EventController`, or any other class.

---

### 8.4 Swap the relational database

`DatabaseClient` uses only Spring `JdbcTemplate` with near-ANSI SQL. To use PostgreSQL:

1. Change `spring.datasource.*` properties to point at a Postgres instance.
2. Replace `strftime('%Y-%m-%dT%H:%M:%fZ','now')` with `NOW()` or `CURRENT_TIMESTAMP`.
3. Replace SQLite's `INTEGER PRIMARY KEY AUTOINCREMENT` with `BIGSERIAL`.

---

### 8.5 Add a new CLI command

```java
@Component
@Command(name = "my-cmd", description = "Does something useful")
public class MyCommand implements Runnable {
    private final StagingStore stagingStore;
    public MyCommand(StagingStore stagingStore) { this.stagingStore = stagingStore; }
    @Override public void run() { ... }
}

// In CliRunner.run():
.addSubcommand(myCommand)
```

---

### 8.6 Extend the report builder with new fields

1. Add the new field key to `CustomReportController.AVAILABLE_FIELDS`.
2. Add a `case` branch in `CustomReportController.projectFields()`.
3. Add the mapping to `COLUMN_LABELS` in the React `ReportTable.tsx`.

No schema changes are required if the new field comes from an existing `StagedEvent` property.

---

## 9. Front-End (React UI) — Component Overview

The UI is a separate Vite + React + TypeScript project in `ui/`. It communicates exclusively through the `/api/reports/*` REST endpoints.

```
ui/src/
├── App.tsx                  Main layout — holds all state, drives the query
│     state: selectedFields, startDate, endDate, result, loading, error
│     calls: fetchAvailableFields() on mount, generateReport() on button click
│
├── api.ts                   Typed fetch wrappers
│     fetchAvailableFields() → GET /api/reports/fields
│     generateReport(req)    → POST /api/reports/generate
│
├── types.ts                 Shared TypeScript interfaces
│     FieldDefinition, ReportQueryRequest, ReportQueryResponse, SortState
│
└── components/
    ├── FieldSelector.tsx    Checkbox list per available field
    │     props: fields[], selected[], onChange
    │     emits: new selected[] on every checkbox toggle or Select All
    │
    └── ReportTable.tsx      Sortable, paginated result table
          props: columns[], rows[], total, startDate, endDate
          local state: sort { column, dir }, page
          features: column-header sort (ASC/DESC toggle), 50 rows/page
                    pagination controls, CSV export (all rows)
```

**Data flow in the UI:**

```
App mounts
  → fetchAvailableFields()
    → setFieldDefs([...])
    → setSelected([...defaultSelected fields])

User clicks "Generate Report"
  → generateReport({ fields, startDate, endDate })
    → setLoading(true)
    → POST /api/reports/generate
    → setResult({ columns, rows, total })

ReportTable renders
  → useMemo: sort rows by (sort.column, sort.dir)
  → slice rows for current page
  → render <th> with click handler → updates sort state
  → "Export CSV" → Blob download of full sorted dataset
```
