package com.reportingtool.api;

import com.reportingtool.api.dto.ReportQueryRequest;
import com.reportingtool.api.dto.ReportQueryResponse;
import com.reportingtool.db.DatabaseClient;
import com.reportingtool.db.model.StagedEvent;
import com.reportingtool.staging.StagingStore;
import com.reportingtool.staging.storage.StorageAdapter;
import jakarta.validation.Valid;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.*;

import java.io.IOException;
import java.util.*;

/**
 * Powers the report-builder UI.
 *
 * POST /api/reports/generate
 *   - Merges flushed events (storage files) with pending events (SQLite staging).
 *   - Filters the combined set by the requested date range.
 *   - Projects only the fields the user selected.
 *   - Returns columns + rows ready for the sortable table.
 *
 * GET /api/reports/fields
 *   - Returns the list of available field definitions so the UI can build
 *     the field-selector dynamically without hard-coding them.
 */
@RestController
@RequestMapping("/api/reports")
public class CustomReportController {

    private static final Logger log = LoggerFactory.getLogger(CustomReportController.class);

    /** All field keys the UI may request. Keep in sync with projectFields(). */
    private static final List<Map<String, Object>> AVAILABLE_FIELDS = List.of(
        fieldDef("customerId", "Customer ID",    true),
        fieldDef("eventType",  "Event Type",     true),
        fieldDef("source",     "Source",         true),
        fieldDef("createdAt",  "Timestamp",      true),
        fieldDef("id",         "Event ID",       false),
        fieldDef("payload",    "Payload (JSON)", false)
    );

    private final StorageAdapter storage;
    private final StagingStore stagingStore;
    private final DatabaseClient db;

    public CustomReportController(StorageAdapter storage, StagingStore stagingStore, DatabaseClient db) {
        this.storage      = storage;
        this.stagingStore = stagingStore;
        this.db           = db;
    }

    // ─── GET /api/reports/fields ──────────────────────────────────────────────

    @GetMapping("/fields")
    public List<Map<String, Object>> availableFields() {
        return AVAILABLE_FIELDS;
    }

    // ─── POST /api/reports/generate ───────────────────────────────────────────

    @PostMapping("/generate")
    public ResponseEntity<ReportQueryResponse> generate(@Valid @RequestBody ReportQueryRequest req) {
        // 1. Collect events from both sources (flushed files + SQLite staging)
        List<StagedEvent> allEvents = new ArrayList<>();

        try {
            allEvents.addAll(storage.readAll());
        } catch (UnsupportedOperationException e) {
            log.warn("Storage backend does not support readAll() — only pending events will be included.");
        } catch (IOException e) {
            log.error("Failed to read storage: {}", e.getMessage());
        }

        // Merge pending (not yet flushed) events — deduplicate by id using a Set
        Set<String> seenIds = new HashSet<>();
        allEvents.forEach(e -> seenIds.add(e.id()));
        stagingStore.getPendingEvents().stream()
          .filter(e -> !seenIds.contains(e.id()))
          .forEach(allEvents::add);

        // 2. Filter by date range (inclusive)
        List<StagedEvent> filtered = allEvents.stream()
            .filter(e -> {
                String date = e.createdAt().substring(0, 10);
                return date.compareTo(req.startDate()) >= 0
                    && date.compareTo(req.endDate())   <= 0;
            })
            .sorted(Comparator.comparing(StagedEvent::createdAt).reversed())
            .toList();

        // 3. Project only requested fields into ordered rows
        List<Map<String, Object>> rows = filtered.stream()
            .map(e -> projectFields(e, req.fields()))
            .toList();

        return ResponseEntity.ok(new ReportQueryResponse(req.fields(), rows, rows.size()));
    }

    // ─── Helpers ──────────────────────────────────────────────────────────────

    private Map<String, Object> projectFields(StagedEvent event, List<String> fields) {
        Map<String, Object> row = new LinkedHashMap<>();
        for (String field : fields) {
            switch (field) {
                case "id"         -> row.put("id",         event.id());
                case "source"     -> row.put("source",     event.source());
                case "eventType"  -> row.put("eventType",  event.eventType());
                case "customerId" -> row.put("customerId", event.customerId());
                case "payload"    -> row.put("payload",    event.payload());
                case "createdAt"  -> row.put("createdAt",  event.createdAt());
                default           -> log.warn("Unknown field requested: {}", field);
            }
        }
        return row;
    }

    private static Map<String, Object> fieldDef(String key, String label, boolean defaultSelected) {
        return Map.of("key", key, "label", label, "defaultSelected", defaultSelected);
    }
}
