/** The audit log's URL search params. An absent key means the filter is unset. */
export interface AuditSearch {
  actor?: string;
  action?: string;
  targetType?: string;
  targetId?: string;
  /** A YYYY-MM-DD day, the first one included. */
  from?: string;
  /** A YYYY-MM-DD day, the last one included. */
  to?: string;
}

const TEXT_KEYS = ["actor", "action", "targetType", "targetId"] as const;
const DATE_KEYS = ["from", "to"] as const;
const ISO_DAY = /^\d{4}-\d{2}-\d{2}$/;

/**
 * The router reads each search value as JSON, so a typed `?targetId=123` arrives as the number 123.
 * Text is read back as text. Empty and whitespace-only values count as unset.
 */
function asText(value: unknown): string | undefined {
  const text = typeof value === "number" ? String(value) : value;
  if (typeof text !== "string") return undefined;
  const trimmed = text.trim();
  return trimmed === "" ? undefined : trimmed;
}

/** A YYYY-MM-DD day that exists. Date rolls 2026-02-30 over into March, so the day must survive a round trip. */
function asDay(value: unknown): string | undefined {
  const day = asText(value);
  if (day === undefined || !ISO_DAY.test(day)) return undefined;
  const time = Date.parse(`${day}T00:00:00Z`);
  if (Number.isNaN(time)) return undefined;
  return new Date(time).toISOString().slice(0, 10) === day ? day : undefined;
}

/** Reads the search params. A value that is not usable is dropped, so a stale or hand-typed link still opens the page. */
export function parseAuditSearch(search: Record<string, unknown>): AuditSearch {
  const result: AuditSearch = {};
  for (const key of TEXT_KEYS) {
    const text = asText(search[key]);
    if (text !== undefined) result[key] = text;
  }
  for (const key of DATE_KEYS) {
    const day = asDay(search[key]);
    if (day !== undefined) result[key] = day;
  }
  return result;
}
