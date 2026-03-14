import type { FieldDefinition } from '../types'

interface Props {
  fields: FieldDefinition[]
  selected: string[]
  onChange: (selected: string[]) => void
}

export default function FieldSelector({ fields, selected, onChange }: Props) {
  const allSelected = selected.length === fields.length

  function toggle(key: string) {
    onChange(
      selected.includes(key)
        ? selected.filter(k => k !== key)
        : [...selected, key]
    )
  }

  function toggleAll() {
    onChange(allSelected ? [] : fields.map(f => f.key))
  }

  return (
    <div className="field-selector">
      <button className="btn-select-all" onClick={toggleAll}>
        {allSelected ? 'Deselect All' : 'Select All'}
      </button>

      <ul className="field-list">
        {fields.map(field => {
          const checked = selected.includes(field.key)
          return (
            <li key={field.key} className="field-item">
              <label className={`field-label ${checked ? 'field-label--checked' : ''}`}>
                <input
                  type="checkbox"
                  className="field-checkbox"
                  checked={checked}
                  onChange={() => toggle(field.key)}
                />
                <span className="field-name">{field.label}</span>
                <span className="field-key">{field.key}</span>
              </label>
            </li>
          )
        })}
      </ul>

      <p className="field-count">
        {selected.length} of {fields.length} selected
      </p>
    </div>
  )
}
