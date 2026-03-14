package com.reportingtool.api.dto;

import jakarta.validation.Valid;
import jakarta.validation.constraints.NotEmpty;
import java.util.List;

/**
 * Payload for POST /events/batch (bulk event ingestion).
 */
public record BatchEventRequest(
    @NotEmpty(message = "events list must not be empty")
    List<@Valid EventRequest> events
) {}
