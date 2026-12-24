/** The day windows the dashboard offers. The type is derived, so the list is the only place to change. */
export const RANGE_OPTIONS = [7, 30, 90] as const;

export type RangeDays = (typeof RANGE_OPTIONS)[number];

const DEFAULT_RANGE: RangeDays = 30;
const DAY_MS = 86_400_000;

/** The dashboard's URL search params. `projectId` absent means all projects. */
export interface AnalyticsSearch {
  range: RangeDays;
  projectId?: string;
}

/** Inclusive ISO dates (UTC) for the last `range` days, ending on `today`. */
export function rangeDates(range: number, today: Date): { from: string; to: string } {
  const end = Date.UTC(today.getUTCFullYear(), today.getUTCMonth(), today.getUTCDate());
  const start = end - (range - 1) * DAY_MS;
  return { from: new Date(start).toISOString().slice(0, 10), to: new Date(end).toISOString().slice(0, 10) };
}

/** Reads the range. The router parses `?range=90` as a number; anything but 7, 30 or 90 falls back to 30. */
export function parseRange(value: unknown): RangeDays {
  const days = typeof value === "string" ? Number(value) : value;
  return RANGE_OPTIONS.find((option) => option === days) ?? DEFAULT_RANGE;
}

/** Route `validateSearch`. Always returns a valid range, and reads a numeric projectId as text. */
export function validateSearch(search: Record<string, unknown>): AnalyticsSearch {
  const result: AnalyticsSearch = { range: parseRange(search.range) };
  const projectId = typeof search.projectId === "number" ? String(search.projectId) : search.projectId;
  if (typeof projectId === "string" && projectId !== "") result.projectId = projectId;
  return result;
}
