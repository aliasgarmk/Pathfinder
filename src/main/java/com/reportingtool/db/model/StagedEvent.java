package com.reportingtool.db.model;

/**
 * Represents one raw event sitting in the SQLite staging table.
 */
public record StagedEvent(
    String id,
    String source,
    String eventType,
    String customerId,
    String payload,       // raw JSON string
    String createdAt,
    int markedDelete
) {}
