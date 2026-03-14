import type { FieldDefinition, ReportQueryRequest, ReportQueryResponse } from './types'

const BASE = '/api/reports'

/** Fetch the list of available fields from the backend. */
export async function fetchAvailableFields(): Promise<FieldDefinition[]> {
  const res = await fetch(`${BASE}/fields`)
  if (!res.ok) throw new Error(`Failed to fetch fields: ${res.statusText}`)
  return res.json()
}

/** Generate a report with the user's selected fields and date range. */
export async function generateReport(req: ReportQueryRequest): Promise<ReportQueryResponse> {
  const res = await fetch(`${BASE}/generate`, {
    method: 'POST',
    headers: { 'Content-Type': 'application/json' },
    body: JSON.stringify(req),
  })
  if (!res.ok) {
    const err = await res.json().catch(() => ({}))
    throw new Error((err as { message?: string }).message ?? `HTTP ${res.status}`)
  }
  return res.json()
}
