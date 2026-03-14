package com.reportingtool.api.dto;

import java.util.List;
import java.util.Map;

/**
 * Response shape for POST /api/reports/generate
 *
 * columns – ordered list of field keys matching the request
 * rows    – each row is a map of fieldKey → value
 * total   – total number of matching rows (before any client-side pagination)
 */
public record ReportQueryResponse(
    List<String> columns,
    List<Map<String, Object>> rows,
    int total
) {}
