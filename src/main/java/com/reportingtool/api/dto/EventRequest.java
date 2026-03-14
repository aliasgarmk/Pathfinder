package com.reportingtool.api.dto;

import jakarta.validation.constraints.NotBlank;
import java.util.Map;

/**
 * Payload for POST /events (single event ingestion).
 */
public record EventRequest(
    @NotBlank(message = "source must not be blank")
    String source,

    @NotBlank(message = "eventType must not be blank")
    String eventType,

    @NotBlank(message = "customerId must not be blank")
    String customerId,

    Map<String, Object> payload   // optional arbitrary JSON
) {
    public EventRequest {
        if (payload == null) payload = Map.of();
    }
}
