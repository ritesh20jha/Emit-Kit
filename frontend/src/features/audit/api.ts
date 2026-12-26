import { infiniteQueryOptions } from "@tanstack/react-query";
import { toAppError } from "@/lib/api/appError";
import { api } from "@/lib/api/client";
import type { components } from "@/lib/api/generated/schema";
import { qk } from "@/lib/api/queryKeys";
import { type AuditSearch, isRangeValid, toAuditQuery } from "./schemas";

export type AuditEventView = components["schemas"]["AuditEventView"];
type PageAuditEventView = components["schemas"]["PageAuditEventView"];

const PAGE_SIZE = 50;

/** The org's audit rows for these filters, one page at a time. Each further page follows the previous nextCursor. */
export function auditQuery(orgId: string, filters: AuditSearch) {
  return infiniteQueryOptions({
    queryKey: qk.orgs.audit(orgId, { ...filters }),
    // An inverted range is never sent: the page shows a message instead.
    enabled: isRangeValid(filters),
    initialPageParam: undefined as string | undefined,
    queryFn: async ({ pageParam }): Promise<PageAuditEventView> => {
      const { data, error, response } = await api.GET("/orgs/{orgId}/audit", {
        params: { path: { orgId }, query: { ...toAuditQuery(filters), cursor: pageParam, limit: PAGE_SIZE } },
      });
      if (!response.ok) throw toAppError(response, error);
      return asPage(data);
    },
    getNextPageParam: (page) => page.nextCursor ?? undefined,
  });
}

/**
 * The CSV download for these filters. A plain link rather than a fetch: the app and its API share an origin, so the
 * session cookie goes with the click. No cursor or limit: the file holds every matching row.
 */
export function auditExportHref(orgId: string, search: AuditSearch): string {
  const params = new URLSearchParams();
  for (const [key, value] of Object.entries(toAuditQuery(search))) {
    if (value !== undefined) params.set(key, value);
  }
  params.set("format", "csv");
  return `/api/v1/orgs/${encodeURIComponent(orgId)}/audit?${params}`;
}

/** The endpoint answers with CSV only for format=csv, which this query never sends, so the body is a page of events. */
function asPage(data: PageAuditEventView | string | undefined): PageAuditEventView {
  if (data === undefined || typeof data === "string") throw new Error("The audit log response was not a page of events.");
  return data;
}
