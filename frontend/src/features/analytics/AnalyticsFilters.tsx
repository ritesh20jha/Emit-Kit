import { useQuery } from "@tanstack/react-query";
import { projectOptionsQuery } from "@/lib/api/projectOptions";
import { Button, type SelectOption, Select } from "@/ui";
import { type AnalyticsSearch, RANGE_OPTIONS } from "./range";

/** Radix Select reserves "" for no selection, so "All projects" is a named value that maps to no projectId. */
const ALL = "all";

export interface AnalyticsFiltersProps {
  orgId: string;
  search: AnalyticsSearch;
  /** Writes the next search. The route turns it into the URL. */
  onChange: (next: AnalyticsSearch) => void;
}

/** The project picker and the date range. Both write the URL, so a filtered view can be shared. */
export function AnalyticsFilters({ orgId, search, onChange }: AnalyticsFiltersProps) {
  const { range, projectId } = search;
  const projects = useQuery(projectOptionsQuery(orgId));
  const list = projects.data ?? [];
  const options: SelectOption[] = [
    { value: ALL, label: "All projects" },
    ...list.map((project) => ({ value: project.id, label: project.repoFullName })),
  ];
  // A project the list does not have, or a list still loading, leaves the trigger empty so the placeholder shows.
  const value = projectId === undefined ? ALL : list.some((project) => project.id === projectId) ? projectId : "";

  return (
    <div className="flex flex-wrap items-center gap-3">
      <Select
        aria-label="Project"
        options={options}
        value={value}
        placeholder={projects.isPending ? "Loading projects…" : "Unknown project"}
        onValueChange={(next) => onChange({ range, projectId: next === ALL ? undefined : next })}
      />
      {projects.isError && (
        <div className="flex items-center gap-2 text-sm text-fg-muted">
          <span role="status">Couldn&apos;t load projects.</span>
          <Button variant="secondary" size="sm" onClick={() => void projects.refetch()}>
            Retry loading projects
          </Button>
        </div>
      )}
      <fieldset className="flex flex-wrap items-center gap-2">
        <legend className="sr-only">Date range</legend>
        <div className="inline-flex items-center gap-0.5 rounded-control border border-border-control bg-surface p-0.5">
          {RANGE_OPTIONS.map((days) => (
            <label key={days} className="relative cursor-pointer">
              <input
                type="radio"
                name="range"
                value={days}
                checked={range === days}
                onChange={() => onChange({ range: days, projectId })}
                className="peer sr-only"
              />
              {/* The selected option gets an accent border and text, and an outline that survives forced colors. */}
              <span className="inline-flex h-7 items-center rounded-control border border-transparent px-3 text-sm font-medium text-fg-muted transition-colors duration-(--duration-fast) hover:text-fg peer-checked:border-accent peer-checked:bg-bg-muted peer-checked:text-accent peer-checked:forced-colors:outline peer-checked:forced-colors:outline-2 peer-focus-visible:outline-2 peer-focus-visible:outline-offset-2 peer-focus-visible:outline-focus">
                {days} days
              </span>
            </label>
          ))}
        </div>
      </fieldset>
    </div>
  );
}
