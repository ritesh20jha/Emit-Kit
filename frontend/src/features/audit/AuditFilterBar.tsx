import { FilterBar, type FilterField, type FilterOption } from "@/ui";
import { AUDIT_ACTIONS, type AuditSearch, parseAuditSearch } from "./schemas";

/** Radix Select reserves "" for no selection, so the Action option that means "no filter" is a named value. */
const ALL_ACTIONS = "all";

/** The keys this bar owns. The router keeps other URL params, and none of them may reach the filters. */
const FILTER_KEYS = ["actor", "action", "targetType", "targetId", "from", "to"] as const;

export interface AuditFilterBarProps {
  search: AuditSearch;
  /** Typing replaces the current history entry; choosing an action adds one. Clear all adds one too. */
  onSearchChange: (next: AuditSearch, options: { replace: boolean }) => void;
}

/** The audit filters as the shared FilterBar shows them. An unset filter is an absent key, and "All actions" is no filter. */
export function AuditFilterBar({ search, onSearchChange }: AuditFilterBarProps) {
  const values: Record<string, string> = {};
  for (const key of FILTER_KEYS) {
    const value = search[key];
    if (typeof value === "string") values[key] = value;
  }

  // A URL can name an action the list does not have. It stays visible so the box never reads blank while filtering.
  const actionOptions: FilterOption[] = [
    { value: ALL_ACTIONS, label: "All actions" },
    ...AUDIT_ACTIONS.map((action) => ({ value: action, label: action })),
  ];
  if (search.action !== undefined && !AUDIT_ACTIONS.some((action) => action === search.action)) {
    actionOptions.push({ value: search.action, label: search.action });
  }
  const fields: FilterField[] = [
    { key: "actor", label: "Actor", kind: "text" },
    { key: "action", label: "Action", kind: "select", placeholder: "All actions", options: actionOptions },
    { key: "targetType", label: "Target type", kind: "text" },
    { key: "targetId", label: "Target id", kind: "text" },
    { key: "from", label: "From", kind: "date" },
    { key: "to", label: "To", kind: "date" },
  ];

  function commit(next: Record<string, string>) {
    const { action: chosen, ...rest } = next;
    const action = chosen === ALL_ACTIONS ? undefined : chosen;
    // Text and date edits replace the entry. An action change adds one, so Back returns to the previous action.
    const replace = action === search.action;
    onSearchChange(parseAuditSearch({ ...rest, action }), { replace });
  }

  return (
    <FilterBar
      fields={fields}
      values={values}
      onChange={commit}
      onClear={() => onSearchChange({}, { replace: false })}
    />
  );
}
