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

/** The Action select's "no filter" option. Radix Select reserves "" for no selection, so the option is a named value. */
export const ALL_ACTIONS = "all";

const TEXT_KEYS = ["actor", "action", "targetType", "targetId"] as const;
const DATE_KEYS = ["from", "to"] as const;
const ISO_DAY = /^\d{4}-\d{2}-\d{2}$/;
/** The years a date may have. 1000 keeps a year being typed (0020) out of the URL; 9998 keeps the day after 9999-12-31 at four digits. */
const FIRST_YEAR = 1000;
const LAST_YEAR = 9998;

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

/** A YYYY-MM-DD day that exists, in a year from 1000 to 9998. Date rolls 2026-02-30 over into March, so the day must survive a round trip. */
function asDay(value: unknown): string | undefined {
  const day = asText(value);
  if (day === undefined || !ISO_DAY.test(day)) return undefined;
  const year = Number(day.slice(0, 4));
  if (year < FIRST_YEAR || year > LAST_YEAR) return undefined;
  const time = Date.parse(`${day}T00:00:00Z`);
  if (Number.isNaN(time)) return undefined;
  return new Date(time).toISOString().slice(0, 10) === day ? day : undefined;
}

/** Reads the search params. A value that is not usable is dropped, so a stale or hand-typed link still opens the page. */
export function parseAuditSearch(search: Record<string, unknown>): AuditSearch {
  // Every key is set, so a dropped value is cleared: the router merges this result over the raw search, which would keep it.
  const result: AuditSearch = {
    actor: undefined,
    action: undefined,
    targetType: undefined,
    targetId: undefined,
    from: undefined,
    to: undefined,
  };
  for (const key of TEXT_KEYS) {
    const text = asText(search[key]);
    if (text === undefined || (key === "action" && text === ALL_ACTIONS)) continue;
    result[key] = text;
  }
  for (const key of DATE_KEYS) {
    const day = asDay(search[key]);
    if (day !== undefined) result[key] = day;
  }
  return result;
}

/** The action names of v2 §4.3 that carry an org. dlq.* rows have no org, so they never appear here. */
export const AUDIT_ACTIONS = [
  "project.create",
  "project.delete",
  "config.update",
  "spec.update",
  "run.trigger",
  "run.cancel",
  "run.rerun",
  "run.approve",
  "run.reject",
  "member.role_change",
  "member.invite",
  "member.remove",
  "token.create",
  "token.revoke",
  "publish.credentials_update",
  "notification.channel_update",
] as const;

/** The API's audit filters. from and to are instants: the first moment of the first day, and the first moment after the last day. */
export interface AuditQueryFilters {
  actor?: string;
  action?: string;
  targetType?: string;
  targetId?: string;
  from?: string;
  to?: string;
}

const DAY_MS = 24 * 60 * 60 * 1000;

/** The day after a YYYY-MM-DD day. UTC arithmetic, so no time zone or daylight saving moves it. */
function dayAfter(day: string): string {
  return new Date(Date.parse(`${day}T00:00:00Z`) + DAY_MS).toISOString().slice(0, 10);
}

/** The filters the API takes. Each day is whole: `from` starts its first moment, and `to` is the first moment after its day, so that day is in range. */
export function toAuditQuery(search: AuditSearch): AuditQueryFilters {
  const query: AuditQueryFilters = {};
  for (const key of TEXT_KEYS) {
    const value = search[key];
    if (value !== undefined) query[key] = value;
  }
  if (search.from !== undefined) query.from = `${search.from}T00:00:00Z`;
  if (search.to !== undefined) query.to = `${dayAfter(search.to)}T00:00:00Z`;
  return query;
}

/** An empty range or one that runs forward. Equal days are a range of one day. */
export function isRangeValid(search: AuditSearch): boolean {
  return search.from === undefined || search.to === undefined || search.from <= search.to;
}
