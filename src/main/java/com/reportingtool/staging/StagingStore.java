package com.reportingtool.staging;

import com.reportingtool.db.model.StagedEvent;

import java.util.List;

/**
 * Abstraction over the staging queue.
 *
 * Two implementations are provided and selected via application.properties:
 *
 *   app.staging-backend=sqlite   (default) — SQLite table, zero extra infra
 *   app.staging-backend=redis             — Redis Stream, higher throughput
 *
 * Deliberately kept narrow: staging is a temporary queue, not a database.
 * Customer-state and batch-audit records live permanently in SQLite regardless
 * of which staging backend is selected.
 */
public interface StagingStore {

    /**
     * Add one event to the staging queue.
     * Does NOT update customer_state — that is the caller's responsibility.
     */
    void insertEvent(String id, String source, String eventType,
                     String customerId, String payload);

    /** Return all events that have not yet been flushed to storage, oldest first. */
    List<StagedEvent> getPendingEvents();

    /**
     * Permanently remove events with the given IDs from the staging queue.
     * Called after a successful storage flush. Atomic where the backend allows it.
     */
    void removeEvents(List<String> ids);

    /** Count of events currently in the staging queue. */
    int getPendingEventCount();
}
