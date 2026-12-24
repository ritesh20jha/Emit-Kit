import { RANGE_OPTIONS, type RangeDays } from "./range";

export interface AnalyticsFiltersProps {
  range: RangeDays;
  onRangeChange: (range: RangeDays) => void;
}

/** The date range as a segmented radio group. Each option is a native radio inside its label. */
export function AnalyticsFilters({ range, onRangeChange }: AnalyticsFiltersProps) {
  return (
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
              onChange={() => onRangeChange(days)}
              className="peer sr-only"
            />
            <span className="inline-flex h-7 items-center rounded-control px-3 text-sm font-medium text-fg-muted transition-colors duration-(--duration-fast) hover:text-fg peer-checked:bg-bg-muted peer-checked:text-fg peer-focus-visible:outline-2 peer-focus-visible:outline-offset-2 peer-focus-visible:outline-focus">
              {days} days
            </span>
          </label>
        ))}
      </div>
    </fieldset>
  );
}
