import { Columns3 } from 'lucide-react';
import {
  COLUMNS,
  DENSITIES,
  isRequiredColumn,
  type ColumnId,
  type Density,
} from '../lib/columns';

/**
 * Column chooser and density (F3.8).
 *
 * A `<details>` disclosure rather than a popover: it is keyboard-native, needs no
 * focus trap, and its checkboxes are the control a screen reader expects. The
 * choice is persisted per instance by the caller.
 */
export function TableSettings({
  available,
  visible,
  density,
  onColumn,
  onDensity,
}: {
  available: ColumnId[];
  visible: ColumnId[];
  density: Density;
  onColumn: (id: ColumnId, checked: boolean) => void;
  onDensity: (density: Density) => void;
}) {
  return (
    <details className="ajm-tablesettings">
      <summary>
        <Columns3 size={14} aria-hidden="true" />
        Columns &amp; density
      </summary>
      <div className="ajm-tablesettings__panel">
        <fieldset>
          <legend>Columns</legend>
          {COLUMNS.filter((column) => available.includes(column.id)).map((column) => {
            const required = isRequiredColumn(column.id);
            return (
              <label key={column.id} className="ajm-tablesettings__option">
                <input
                  type="checkbox"
                  checked={visible.includes(column.id)}
                  disabled={required}
                  onChange={(event) => onColumn(column.id, event.target.checked)}
                />
                {column.label}
                {required ? <span className="ajm-muted"> · always</span> : null}
              </label>
            );
          })}
        </fieldset>

        <fieldset>
          <legend>Density</legend>
          {DENSITIES.map((value) => (
            <label key={value} className="ajm-tablesettings__option">
              <input
                type="radio"
                name="ajm-density"
                value={value}
                checked={density === value}
                onChange={() => onDensity(value)}
              />
              {value === 'comfortable' ? 'Comfortable' : 'Compact'}
            </label>
          ))}
        </fieldset>
      </div>
    </details>
  );
}
