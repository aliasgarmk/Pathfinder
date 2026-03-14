import { useState, useMemo } from 'react'
import type { SortState } from '../types'

// ─── Constants ────────────────────────────────────────────────────────────────

const PAGE_SIZE = 50

/** Human-readable column headers */
const COLUMN_LABELS: Record<string, string> = {
  id:         'Event ID',
  source:     'Source',
  eventType:  'Event Type',
  customerId: 'Customer ID',
  payload:    'Payload',
  createdAt:  'Timestamp',
}

// ─── Props ────────────────────────────────────────────────────────────────────

interface Props {
  columns:   string[]
  rows:      Record<string, unknown>[]
  total:     number
  startDate: string
  endDate:   string
}

// ─── Component ────────────────────────────────────────────────────────────────

export default function ReportTable({ columns, rows, total, startDate, endDate }: Props) {
  const [sort, setSort]   = useState<SortState>({ column: columns[0] ?? '', dir: 'asc' })
  const [page, setPage]   = useState(1)

  // ── Sorting ──────────────────────────────────────────────────────────────

  function handleHeaderClick(col: string) {
    setSort(prev =>
      prev.column === col
        ? { column: col, dir: prev.dir === 'asc' ? 'desc' : 'asc' }
        : { column: col, dir: 'asc' }
    )
    setPage(1)
  }

  const sorted = useMemo(() => {
    return [...rows].sort((a, b) => {
      const av = String(a[sort.column] ?? '')
      const bv = String(b[sort.column] ?? '')
      const cmp = av.localeCompare(bv, undefined, { numeric: true, sensitivity: 'base' })
      return sort.dir === 'asc' ? cmp : -cmp
    })
  }, [rows, sort])

  // ── Pagination ───────────────────────────────────────────────────────────

  const totalPages  = Math.max(1, Math.ceil(sorted.length / PAGE_SIZE))
  const currentPage = Math.min(page, totalPages)
  const pageRows    = sorted.slice((currentPage - 1) * PAGE_SIZE, currentPage * PAGE_SIZE)

  // ── CSV Export ───────────────────────────────────────────────────────────

  function exportCsv() {
    const header = columns.map(c => COLUMN_LABELS[c] ?? c).join(',')
    const body   = sorted.map(row =>
      columns.map(c => {
        const val = String(row[c] ?? '')
        return val.includes(',') || val.includes('"') || val.includes('\n')
          ? `"${val.replace(/"/g, '""')}"`
          : val
      }).join(',')
    ).join('\n')

    const blob = new Blob([`${header}\n${body}`], { type: 'text/csv' })
    const url  = URL.createObjectURL(blob)
    const a    = document.createElement('a')
    a.href     = url
    a.download = `report_${startDate}_to_${endDate}.csv`
    a.click()
    URL.revokeObjectURL(url)
  }

  // ── Cell rendering ───────────────────────────────────────────────────────

  function renderCell(col: string, value: unknown): string {
    if (value === null || value === undefined) return '—'
    const str = String(value)
    if (col === 'payload' && str.length > 60) return str.slice(0, 60) + '…'
    if (col === 'createdAt') return str.replace('T', ' ').replace('Z', ' UTC')
    return str
  }

  // ── Render ───────────────────────────────────────────────────────────────

  return (
    <div className="report-container">
      {/* Results header */}
      <div className="results-header">
        <div className="results-info">
          <span className="results-count">{total.toLocaleString()}</span>
          <span className="results-label"> results</span>
          <span className="results-range"> from {startDate} to {endDate}</span>
        </div>
        <div className="results-actions">
          <span className="pagination-info">
            Page {currentPage} of {totalPages}
          </span>
          <button
            className="btn-export"
            onClick={exportCsv}
            disabled={rows.length === 0}
            title="Export all rows as CSV"
          >
            Export CSV
          </button>
        </div>
      </div>

      {/* Table */}
      <div className="table-wrapper">
        <table className="report-table">
          <thead>
            <tr>
              {columns.map(col => {
                const isActive = sort.column === col
                return (
                  <th
                    key={col}
                    className={`th ${isActive ? 'th--active' : ''}`}
                    onClick={() => handleHeaderClick(col)}
                    title={`Sort by ${COLUMN_LABELS[col] ?? col}`}
                  >
                    <span className="th-content">
                      <span>{COLUMN_LABELS[col] ?? col}</span>
                      <span className="sort-icon">
                        {isActive
                          ? sort.dir === 'asc' ? '▲' : '▼'
                          : <span className="sort-icon--idle">⇅</span>
                        }
                      </span>
                    </span>
                  </th>
                )
              })}
            </tr>
          </thead>
          <tbody>
            {pageRows.length === 0 ? (
              <tr>
                <td colSpan={columns.length} className="td-empty">
                  No events found for the selected criteria.
                </td>
              </tr>
            ) : (
              pageRows.map((row, i) => (
                <tr key={i} className={`tr ${i % 2 === 0 ? 'tr--even' : 'tr--odd'}`}>
                  {columns.map(col => (
                    <td
                      key={col}
                      className={`td td--${col}`}
                      title={col === 'payload' ? String(row[col] ?? '') : undefined}
                    >
                      {renderCell(col, row[col])}
                    </td>
                  ))}
                </tr>
              ))
            )}
          </tbody>
        </table>
      </div>

      {/* Pagination controls */}
      {totalPages > 1 && (
        <div className="pagination">
          <button
            className="btn-page"
            onClick={() => setPage(1)}
            disabled={currentPage === 1}
          >
            «
          </button>
          <button
            className="btn-page"
            onClick={() => setPage(p => Math.max(1, p - 1))}
            disabled={currentPage === 1}
          >
            ‹ Prev
          </button>

          {/* Page number pills */}
          {Array.from({ length: Math.min(5, totalPages) }, (_, i) => {
            const start  = Math.max(1, Math.min(currentPage - 2, totalPages - 4))
            const pageNo = start + i
            return pageNo <= totalPages ? (
              <button
                key={pageNo}
                className={`btn-page ${pageNo === currentPage ? 'btn-page--active' : ''}`}
                onClick={() => setPage(pageNo)}
              >
                {pageNo}
              </button>
            ) : null
          })}

          <button
            className="btn-page"
            onClick={() => setPage(p => Math.min(totalPages, p + 1))}
            disabled={currentPage === totalPages}
          >
            Next ›
          </button>
          <button
            className="btn-page"
            onClick={() => setPage(totalPages)}
            disabled={currentPage === totalPages}
          >
            »
          </button>
        </div>
      )}
    </div>
  )
}
