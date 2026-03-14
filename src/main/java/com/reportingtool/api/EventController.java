package com.reportingtool.api;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.reportingtool.api.dto.BatchEventRequest;
import com.reportingtool.api.dto.EventRequest;
import com.reportingtool.db.DatabaseClient;
import com.reportingtool.db.model.CustomerState;
import com.reportingtool.staging.StagingStore;
import jakarta.validation.Valid;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.*;

import java.util.List;
import java.util.Map;
import java.util.UUID;

@RestController
@RequestMapping("/events")
public class EventController {

    private final StagingStore stagingStore;
    private final DatabaseClient db;
    private final ObjectMapper objectMapper;

    public EventController(StagingStore stagingStore, DatabaseClient db, ObjectMapper objectMapper) {
        this.stagingStore = stagingStore;
        this.db = db;
        this.objectMapper = objectMapper;
    }

    // ─── POST /events ─────────────────────────────────────────────────────────

    @PostMapping
    public ResponseEntity<Map<String, String>> ingestEvent(@Valid @RequestBody EventRequest req)
            throws JsonProcessingException {
        String id = UUID.randomUUID().toString();
        String payload = objectMapper.writeValueAsString(req.payload());
        stagingStore.insertEvent(id, req.source(), req.eventType(), req.customerId(), payload);
        db.upsertCustomerState(req.customerId(), req.eventType(), id);
        return ResponseEntity.status(HttpStatus.CREATED)
                             .body(Map.of("id", id, "message", "Event staged successfully"));
    }

    // ─── POST /events/batch ───────────────────────────────────────────────────

    @PostMapping("/batch")
    public ResponseEntity<Map<String, Object>> ingestBatch(@Valid @RequestBody BatchEventRequest req)
            throws JsonProcessingException {
        var staged = new java.util.ArrayList<Map<String, String>>();
        for (EventRequest evt : req.events()) {
            String id = UUID.randomUUID().toString();
            String payload = objectMapper.writeValueAsString(evt.payload());
            stagingStore.insertEvent(id, evt.source(), evt.eventType(), evt.customerId(), payload);
            db.upsertCustomerState(evt.customerId(), evt.eventType(), id);
            staged.add(Map.of("id", id, "customerId", evt.customerId(), "eventType", evt.eventType()));
        }
        return ResponseEntity.status(HttpStatus.CREATED)
                             .body(Map.of("staged", staged.size(), "events", staged));
    }

    // ─── GET /events/state ────────────────────────────────────────────────────

    @GetMapping("/state")
    public List<CustomerState> getAllStates() {
        return db.getAllCustomerStates();
    }

    // ─── GET /events/state/{customerId} ───────────────────────────────────────

    @GetMapping("/state/{customerId}")
    public ResponseEntity<CustomerState> getState(@PathVariable String customerId) {
        CustomerState state = db.getCustomerState(customerId);
        if (state == null) {
            return ResponseEntity.notFound().build();
        }
        return ResponseEntity.ok(state);
    }

    // ─── GET /health ──────────────────────────────────────────────────────────

    @GetMapping("/health")
    public Map<String, String> health() {
        return Map.of("status", "ok", "timestamp", java.time.Instant.now().toString());
    }
}
