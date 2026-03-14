import { useState, useEffect, useCallback } from 'react'
import { fetchAvailableFields, generateReport } from './api'
import type { FieldDefinition, ReportQueryResponse } from './types'
import FieldSelector from './components/FieldSelector'
import ReportTable from './components/ReportTable'

// ─── Date helpers ─────────────────────────────────────────────────────────────

function today(): string {
  return new Date().toISOString().slice(0, 10)
}

function daysAgo(n: number): string {
  const d = new Date()
  d.setDate(d.getDate() - n)
  return d.toISOString().slice(0, 10)
}

// ─── App ─────────────────────────────────────────────────────────────────────

export default function App() {
  const [fieldDefs, setFieldDefs]       = useState<FieldDefinition[]>([])
  const [selectedFields, setSelected]   = useState<string[]>([])
  const [startDate, setStartDate]       = useState(daysAgo(30))
  const [endDate, setEndDate]           = useState(today())
  const [result, setResult]             = useState<ReportQueryResponse | null>(null)
  const [loading, setLoading]           = useState(false)
  const [error, setError]               = useState<string | null>(null)
  const [fieldsLoading, setFieldsLoading] = useState(true)

  // Load available fields on mount
  useEffect(() => {
    fetchAvailableFields()
      .then(defs => {
        setFieldDefs(defs)
        setSelected(defs.filter(d => d.defaultSelected).map(d => d.key))
      })
      .catch(() => setError('Could not connect to the backend. Is the Spring Boot server running?'))
      .finally(() => setFieldsLoading(false))
  }, [])

  const handleGenerate = useCallback(async () => {
    if (selectedFields.length === 0) return
    setLoading(true)
    setError(null)
    setResult(null)
    try {
      const data = await generateReport({ fields: selectedFields, startDate, endDate })
      setResult(data)
    } catch (e) {
      setError((e as Error).message)
    } finally {
      setLoading(false)
    }
  }, [selectedFields, startDate, endDate])

  const canGenerate = selectedFields.length > 0 && startDate <= endDate && !loading

  return (
    <div className="app">
      {/* ── Header ── */}
      <header className="app-header">
        <div className="header-brand">
          <span className="header-icon">📊</span>
          <span className="header-title">Reporting Tool</span>
        </div>
        <span className="header-sub">Event Analytics Dashboard</span>
      </header>

      <div className="app-body">
        {/* ── Sidebar ── */}
        <aside className="sidebar">
          <section className="sidebar-section">
            <h2 className="sidebar-heading">Time Range</h2>
            <div className="date-group">
              <label className="date-label" htmlFor="start-date">From</label>
              <input
                id="start-date"
                type="date"
                className="date-input"
                value={startDate}
                max={endDate}
                onChange={e => setStartDate(e.target.value)}
              />
            </div>
            <div className="date-group">
              <label className="date-label" htmlFor="end-date">To</label>
              <input
                id="end-date"
                type="date"
                className="date-input"
                value={endDate}
                min={startDate}
                max={today()}
                onChange={e => setEndDate(e.target.value)}
              />
            </div>
            {startDate > endDate && (
              <p className="date-error">Start date must be before end date.</p>
            )}
          </section>

          <section className="sidebar-section">
            <h2 className="sidebar-heading">Fields</h2>
            {fieldsLoading ? (
              <p className="loading-text">Loading fields…</p>
            ) : (
              <FieldSelector
                fields={fieldDefs}
                selected={selectedFields}
                onChange={setSelected}
              />
            )}
            {selectedFields.length === 0 && !fieldsLoading && (
              <p className="date-error">Select at least one field.</p>
            )}
          </section>

          <div className="sidebar-footer">
            <button
              className="btn-generate"
              onClick={handleGenerate}
              disabled={!canGenerate}
            >
              {loading ? (
                <><span className="spinner" /> Generating…</>
              ) : (
                'Generate Report'
              )}
            </button>
          </div>
        </aside>

        {/* ── Main content ── */}
        <main className="content">
          {error && (
            <div className="error-banner">
              <span className="error-icon">⚠</span>
              <span>{error}</span>
            </div>
          )}

          {!result && !loading && !error && (
            <div className="empty-state">
              <div className="empty-icon">📋</div>
              <h3>No report generated yet</h3>
              <p>Select fields and a date range, then click <strong>Generate Report</strong>.</p>
            </div>
          )}

          {loading && (
            <div className="empty-state">
              <div className="loading-ring" />
              <h3>Generating report…</h3>
              <p>Reading events and applying filters.</p>
            </div>
          )}

          {result && !loading && (
            <ReportTable
              columns={result.columns}
              rows={result.rows}
              total={result.total}
              startDate={startDate}
              endDate={endDate}
            />
          )}
        </main>
      </div>
    </div>
  )
}
