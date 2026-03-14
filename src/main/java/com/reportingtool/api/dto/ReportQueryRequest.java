package com.reportingtool.api.dto;

import jakarta.validation.constraints.NotEmpty;
import jakarta.validation.constraints.NotBlank;
import java.util.List;

/**
 * Payload for POST /api/reports/generate
 *
 * The UI sends the list of fields the user selected and the date range they want.
 */
public record ReportQueryRequest(

    /** Field keys to include, e.g. ["customerId", "eventType", "source", "createdAt"] */
    @NotEmpty(message = "At least one field must be selected")
    List<String> fields,

    /** Inclusive start date — YYYY-MM-DD */
    @NotBlank(message = "startDate is required")
    String startDate,

    /** Inclusive end date — YYYY-MM-DD */
    @NotBlank(message = "endDate is required")
    String endDate
) {}
