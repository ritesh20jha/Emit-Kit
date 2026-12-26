import { FilterBar, type FilterField } from "@/ui";
import { AUDIT_ACTIONS, type AuditSearch, parseAuditSearch } from "./schemas";

/** Radix Select reserves "" for no selection, so the Action option that means "no filter" is a named value. */
const ALL_ACTIONS = "all";

const FIELDS: FilterField[] = [
  { key: "actor", label: "Actor", kind: "text" },
  {
    key: "action",
    label: "Action",
    kind: "select",
    placeholder: "All actions",
    options: [{ value: ALL_ACTIONS, label: "All actions" }, ...AUDIT_ACTIONS.map((action) => ({ value: action, label: action }))],
  },
  { key: "targetType", label: "Target type", kind: "text" },
  { key: "targetId", label: "Target id", kind: "text" },
  { key: "from", label: "From", kind: "date" },
  { key: "to", label: "To", kind: "date" },
];

export interface AuditFilterBarProps {
  search: AuditSearch;
  /** Typing replaces the current history entry; choosing an action, or clearing everything, adds one. */
  onSearchChange: (next: AuditSearch, options: { replace: boolean }) => void;
}

/** The audit filters as the shared FilterBar shows them. An unset filter is an absent key, and "All actions" is no filter. */
export function AuditFilterBar({ search, onSearchChange }: AuditFilterBarProps) {
  const values: Record<string, string> = {};
  for (const [key, value] of Object.entries(search)) {
    if (value !== undefined) values[key] = value;
  }

  function commit(next: Record<string, string>) {
    const { action: chosen, ...rest } = next;
    const action = chosen === ALL_ACTIONS ? undefined : chosen;
    const changedAction = action !== search.action;
    // Choosing an action or clearing everything adds an entry, so Back returns to the filters before it.
    const replace = !changedAction && Object.keys(next).length > 0;
    onSearchChange(parseAuditSearch({ ...rest, action }), { replace });
  }

  return <FilterBar fields={FIELDS} values={values} onChange={commit} />;
}
