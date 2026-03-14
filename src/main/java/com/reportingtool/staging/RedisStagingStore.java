package com.reportingtool.staging;

import com.reportingtool.db.model.StagedEvent;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.data.domain.Range;
import org.springframework.data.redis.connection.stream.MapRecord;
import org.springframework.data.redis.connection.stream.RecordId;
import org.springframework.data.redis.connection.stream.StreamRecords;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.stereotype.Service;

import java.time.Instant;
import java.util.*;

/**
 * Staging backend backed by a Redis Stream.
 *
 * Active when app.staging-backend=redis.
 *
 * ── Redis key layout ──────────────────────────────────────────────────────
 *
 *   staging:events          Stream — one entry per staged event.
 *                           Entry fields: id, source, eventType, customerId,
 *                                         payload, createdAt
 *
 *   staging:id-index        Hash   — maps our UUID → Redis stream entry ID.
 *                           Needed to translate from our domain IDs back to
 *                           the stream entry IDs required for XDEL.
 *
 * ── Why a Stream? ─────────────────────────────────────────────────────────
 *   - Naturally ordered (millisecond-precision entry IDs).
 *   - Supports consumer groups if you ever scale out to multiple flush workers.
 *   - XDEL is O(1) per entry and does not block readers.
 *   - XLEN is O(1) — cheap count without a full scan.
 *
 * ── Durability note ───────────────────────────────────────────────────────
 *   Redis is memory-first. To avoid event loss on a crash, enable persistence
 *   in redis.conf:
 *       appendonly yes
 *       appendfsync everysec    # or "always" for stronger durability
 */
@Service
@ConditionalOnProperty(name = "app.staging-backend", havingValue = "redis")
public class RedisStagingStore implements StagingStore {

    private static final Logger log = LoggerFactory.getLogger(RedisStagingStore.class);

    static final String STREAM_KEY   = "staging:events";
    static final String ID_INDEX_KEY = "staging:id-index";

    private final StringRedisTemplate redis;

    public RedisStagingStore(StringRedisTemplate redis) {
        this.redis = redis;
    }

    // ─── Write ────────────────────────────────────────────────────────────────

    @Override
    public void insertEvent(String id, String source, String eventType,
                            String customerId, String payload) {
        // 1. XADD staging:events * id <uuid> source <s> eventType <et> ...
        Map<String, String> fields = new LinkedHashMap<>();
        fields.put("id",         id);
        fields.put("source",     source);
        fields.put("eventType",  eventType);
        fields.put("customerId", customerId);
        fields.put("payload",    payload);
        fields.put("createdAt",  Instant.now().toString());

        @SuppressWarnings("unchecked")
        MapRecord<String, String, String> record =
            (MapRecord<String, String, String>) (MapRecord<?, ?, ?>) StreamRecords
                .mapBacked(fields)
                .withStreamKey(STREAM_KEY);

        RecordId streamEntryId = redis.opsForStream().add(record);

        // 2. HSET staging:id-index <uuid> <streamEntryId>
        //    Allows removeEvents() to look up the stream ID from our UUID.
        if (streamEntryId != null) {
            redis.opsForHash().put(ID_INDEX_KEY, id, streamEntryId.getValue());
        } else {
            log.warn("Redis XADD returned null RecordId for event {}", id);
        }
    }

    // ─── Read ─────────────────────────────────────────────────────────────────

    @Override
    public List<StagedEvent> getPendingEvents() {
        // XRANGE staging:events - +  (full stream, oldest first)
        List<MapRecord<String, Object, Object>> records =
            redis.opsForStream().range(STREAM_KEY, Range.unbounded());

        if (records == null || records.isEmpty()) return List.of();

        return records.stream()
            .map(r -> {
                Map<Object, Object> f = r.getValue();
                return new StagedEvent(
                    str(f, "id"),
                    str(f, "source"),
                    str(f, "eventType"),
                    str(f, "customerId"),
                    str(f, "payload"),
                    str(f, "createdAt"),
                    0   // markedDelete — not applicable for Redis
                );
            })
            .toList();
    }

    // ─── Delete ───────────────────────────────────────────────────────────────

    @Override
    public void removeEvents(List<String> ids) {
        if (ids.isEmpty()) return;

        // 1. Look up stream entry IDs from our UUIDs (HMGET)
        List<Object> rawEntryIds = redis.opsForHash().multiGet(ID_INDEX_KEY, new ArrayList<>(ids));

        RecordId[] toDelete = rawEntryIds.stream()
            .filter(Objects::nonNull)
            .map(v -> RecordId.of(v.toString()))
            .toArray(RecordId[]::new);

        // 2. XDEL staging:events <entryId> ...
        if (toDelete.length > 0) {
            redis.opsForStream().delete(STREAM_KEY, toDelete);
        }

        // 3. HDEL staging:id-index <uuid> ...
        redis.opsForHash().delete(ID_INDEX_KEY, ids.toArray());

        log.debug("Removed {} events from Redis staging stream.", toDelete.length);
    }

    // ─── Count ────────────────────────────────────────────────────────────────

    @Override
    public int getPendingEventCount() {
        Long size = redis.opsForStream().size(STREAM_KEY);
        return size == null ? 0 : size.intValue();
    }

    // ─── Helpers ─────────────────────────────────────────────────────────────

    private static String str(Map<Object, Object> map, String key) {
        Object val = map.get(key);
        return val == null ? "" : val.toString();
    }
}
