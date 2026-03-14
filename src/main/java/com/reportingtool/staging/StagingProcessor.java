package com.reportingtool.staging;

import com.reportingtool.db.DatabaseClient;
import com.reportingtool.db.model.StagedEvent;
import com.reportingtool.staging.storage.StorageAdapter;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Service;

import java.io.IOException;
import java.time.Instant;
import java.time.ZoneOffset;
import java.time.format.DateTimeFormatter;
import java.util.List;
import java.util.UUID;

/**
 * Handles the "staging → storage" flush pipeline.
 *
 * Flow:
 *  1. Read all pending events from the configured StagingStore (SQLite or Redis).
 *  2. Write them as a JSON batch to the configured storage backend (local or S3).
 *  3. On success: remove events from StagingStore, record batch as "success" in SQLite.
 *  4. On error:  record batch as "error" in SQLite, leave events in staging for retry.
 *
 * The batch-audit log always goes to SQLite regardless of which staging backend
 * is active — it is permanent operational history, not temporary queue data.
 *
 * The cron schedule is configured via app.cron.staging in application.properties.
 */
@Service
public class StagingProcessor {

    private static final Logger log = LoggerFactory.getLogger(StagingProcessor.class);
    private static final DateTimeFormatter DATE_FMT =
        DateTimeFormatter.ofPattern("yyyy/MM/dd").withZone(ZoneOffset.UTC);

    private final StagingStore stagingStore;
    private final DatabaseClient db;
    private final StorageAdapter storage;

    public StagingProcessor(StagingStore stagingStore, DatabaseClient db, StorageAdapter storage) {
        this.stagingStore = stagingStore;
        this.db           = db;
        this.storage      = storage;
    }

    /**
     * Scheduled flush — runs on the cron defined in application.properties.
     * Also callable directly from the CLI ({@code flush} command).
     */
    @Scheduled(cron = "${app.cron.staging}")
    public FlushResult flush() {
        List<StagedEvent> events = stagingStore.getPendingEvents();
        if (events.isEmpty()) {
            log.info("Staging flush: no pending events.");
            return new FlushResult(0, null);
        }

        String batchId    = UUID.randomUUID().toString();
        String datePath   = DATE_FMT.format(Instant.now());
        String storageKey = datePath + "/" + batchId;
        String startedAt  = Instant.now().toString();

        db.insertBatch(batchId, events.size(), storageKey, startedAt);

        try {
            String writtenTo = storage.write(storageKey, events);
            List<String> ids = events.stream().map(StagedEvent::id).toList();
            stagingStore.removeEvents(ids);                            // atomic remove from queue
            db.updateBatchStatus(batchId, "success", Instant.now().toString());
            log.info("Flushed {} events → {}", events.size(), writtenTo);
            return new FlushResult(events.size(), writtenTo);
        } catch (IOException e) {
            db.updateBatchStatus(batchId, "error", Instant.now().toString());
            log.error("Staging flush failed for batch {}: {}", batchId, e.getMessage());
            throw new RuntimeException("Staging flush failed", e);
        }
    }

    /** Simple value object returned by {@link #flush()}. */
    public record FlushResult(int flushed, String storageKey) {}
}
