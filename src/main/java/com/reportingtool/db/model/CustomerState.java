package com.reportingtool.db.model;

/**
 * Latest known state for a single customer.
 * Updated on every event received — gives instant "what step is this customer on?"
 */
public record CustomerState(
    String customerId,
    String currentState,   // last event_type seen for this customer
    String lastEventId,
    String updatedAt
) {}
