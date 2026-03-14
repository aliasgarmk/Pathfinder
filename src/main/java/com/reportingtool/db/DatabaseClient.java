package com.reportingtool.db;

import com.reportingtool.db.model.CustomerState;
import com.reportingtool.db.model.StagedEvent;
import jakarta.annotation.PostConstruct;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.RowMapper;
import org.springframework.stereotype.Repository;

import java.util.List;

/**
 * All SQLite interactions live here.
 *
 * Tables:
 *   staged_events      – raw events waiting to be flushed to storage
 *   processed_batches  – audit log of every flush run
 *   customer_state     – latest state per customer (upserted on every event)
 */
@Repository
public class DatabaseClient {

    private static final Logger log = LoggerFactory.getLogger(DatabaseClient.class);

    private final JdbcTemplate jdbc;

    public DatabaseClient(JdbcTemplate jdbc) {
        this.jdbc = jdbc;
    }

    // ─── Schema init ─────────────────────────────────────────────────────────

    @PostConstruct
    public void initSchema() {
        jdbc.execute("""
            CREATE TABLE IF NOT EXISTS staged_events (
                id            TEXT PRIMARY KEY,
                source        TEXT NOT NULL,
                event_type    TEXT NOT NULL,
                customer_id   TEXT NOT NULL,
                payload       TEXT NOT NULL,
                created_at    TEXT NOT NULL DEFAULT (strftime('%Y-%m-%dT%H:%M:%fZ','now')),
                marked_delete INTEGER NOT NULL DEFAULT 0
            )
            """);
        jdbc.execute("""
            CREATE INDEX IF NOT EXISTS idx_staged_customer
                ON staged_events (customer_id)
            """);
        jdbc.execute("""
            CREATE INDEX IF NOT EXISTS idx_staged_marked
                ON staged_events (marked_delete)
            """);
        jdbc.execute("""
            CREATE TABLE IF NOT EXISTS processed_batches (
                id          INTEGER PRIMARY KEY AUTOINCREMENT,
                batch_id    TEXT NOT NULL,
                event_count INTEGER NOT NULL,
                storage_key TEXT NOT NULL,
                started_at  TEXT NOT NULL,
                finished_at TEXT,
                status      TEXT NOT NULL DEFAULT 'pending'
            )
            """);
        jdbc.execute("""
            CREATE TABLE IF NOT EXISTS customer_state (
                customer_id   TEXT PRIMARY KEY,
                current_state TEXT NOT NULL,
                last_event_id TEXT NOT NULL,
                updated_at    TEXT NOT NULL
            )
            """);
        log.info("Database schema initialised.");
    }

    // ─── Row mappers ─────────────────────────────────────────────────────────

    private static final RowMapper<StagedEvent> STAGED_EVENT_MAPPER = (rs, row) -> new StagedEvent(
        rs.getString("id"),
        rs.getString("source"),
        rs.getString("event_type"),
        rs.getString("customer_id"),
        rs.getString("payload"),
        rs.getString("created_at"),
        rs.getInt("marked_delete")
    );

    private static final RowMapper<CustomerState> CUSTOMER_STATE_MAPPER = (rs, row) -> new CustomerState(
        rs.getString("customer_id"),
        rs.getString("current_state"),
        rs.getString("last_event_id"),
        rs.getString("updated_at")
    );

    // ─── Staged-event operations ──────────────────────────────────────────────

    /**
     * Insert a raw event into the SQLite staging table only.
     * Does NOT update customer_state — call upsertCustomerState() separately.
     * Used by SqliteStagingStore.
     */
    public void insertStagedEvent(String id, String source, String eventType,
                                  String customerId, String payload) {
        jdbc.update("""
            INSERT INTO staged_events (id, source, event_type, customer_id, payload)
            VALUES (?, ?, ?, ?, ?)
            """, id, source, eventType, customerId, payload);
    }

    /**
     * Upsert the current state of a customer.
     * Called by EventController after every successful event ingestion,
     * regardless of which staging backend is active.
     */
    public void upsertCustomerState(String customerId, String eventType, String eventId) {
        jdbc.update("""
            INSERT INTO customer_state (customer_id, current_state, last_event_id, updated_at)
            VALUES (?, ?, ?, strftime('%Y-%m-%dT%H:%M:%fZ','now'))
            ON CONFLICT(customer_id) DO UPDATE SET
                current_state = excluded.current_state,
                last_event_id = excluded.last_event_id,
                updated_at    = excluded.updated_at
            """, customerId, eventType, eventId);
    }

    public List<StagedEvent> getPendingEvents() {
        return jdbc.query(
            "SELECT * FROM staged_events WHERE marked_delete = 0 ORDER BY created_at",
            STAGED_EVENT_MAPPER
        );
    }

    public void markForDeletion(List<String> ids) {
        if (ids.isEmpty()) return;
        String placeholders = "?,".repeat(ids.size());
        placeholders = placeholders.substring(0, placeholders.length() - 1);
        Object[] args = ids.toArray();
        jdbc.update("UPDATE staged_events SET marked_delete = 1 WHERE id IN (" + placeholders + ")", args);
    }

    public int deleteFlagged() {
        return jdbc.update("DELETE FROM staged_events WHERE marked_delete = 1");
    }

    // ─── Batch-audit operations ───────────────────────────────────────────────

    public void insertBatch(String batchId, int eventCount, String storageKey, String startedAt) {
        jdbc.update("""
            INSERT INTO processed_batches (batch_id, event_count, storage_key, started_at)
            VALUES (?, ?, ?, ?)
            """, batchId, eventCount, storageKey, startedAt);
    }

    public void updateBatchStatus(String batchId, String status, String finishedAt) {
        jdbc.update(
            "UPDATE processed_batches SET status = ?, finished_at = ? WHERE batch_id = ?",
            status, finishedAt, batchId
        );
    }

    // ─── Customer-state operations ────────────────────────────────────────────

    public CustomerState getCustomerState(String customerId) {
        List<CustomerState> result = jdbc.query(
            "SELECT * FROM customer_state WHERE customer_id = ?",
            CUSTOMER_STATE_MAPPER, customerId
        );
        return result.isEmpty() ? null : result.get(0);
    }

    public List<CustomerState> getAllCustomerStates() {
        return jdbc.query("SELECT * FROM customer_state ORDER BY updated_at DESC", CUSTOMER_STATE_MAPPER);
    }

    public int getPendingEventCount() {
        Integer count = jdbc.queryForObject(
            "SELECT COUNT(*) FROM staged_events WHERE marked_delete = 0", Integer.class
        );
        return count == null ? 0 : count;
    }
}
