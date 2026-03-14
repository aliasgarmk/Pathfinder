/** A field definition as returned by GET /api/reports/fields */
export interface FieldDefinition {
  key: string
  label: string
  defaultSelected: boolean
}

/** Request body for POST /api/reports/generate */
export interface ReportQueryRequest {
  fields: string[]
  startDate: string   // YYYY-MM-DD
  endDate: string     // YYYY-MM-DD
}

/** Response shape from POST /api/reports/generate */
export interface ReportQueryResponse {
  columns: string[]
  rows: Record<string, unknown>[]
  total: number
}

/** Sort direction for the table */
export type SortDir = 'asc' | 'desc'

/** Active sort state */
export interface SortState {
  column: string
  dir: SortDir
}
