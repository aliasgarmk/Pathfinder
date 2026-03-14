package com.reportingtool.staging;

import com.reportingtool.db.DatabaseClient;
import com.reportingtool.db.model.StagedEvent;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.stereotype.Service;

import java.util.List;

/**
 * Staging backend backed by the existing SQLite table.
 *
 * Active when app.staging-backend=sqlite (default).
 *
 * The mark-then-delete two-phase pattern from the original design is preserved
 * internally but exposed as a single atomic removeEvents() to the caller.
 */
@Service
@ConditionalOnProperty(name = "app.staging-backend", havingValue = "sqlite", matchIfMissing = true)
public class SqliteStagingStore implements StagingStore {

    private final DatabaseClient db;

    public SqliteStagingStore(DatabaseClient db) {
        this.db = db;
    }

    @Override
    public void insertEvent(String id, String source, String eventType,
                            String customerId, String payload) {
        db.insertStagedEvent(id, source, eventType, customerId, payload);
    }

    @Override
    public List<StagedEvent> getPendingEvents() {
        return db.getPendingEvents();
    }

    @Override
    public void removeEvents(List<String> ids) {
        if (ids.isEmpty()) return;
        db.markForDeletion(ids);
        db.deleteFlagged();
    }

    @Override
    public int getPendingEventCount() {
        return db.getPendingEventCount();
    }
}
