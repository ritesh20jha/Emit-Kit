import { http, HttpResponse } from "msw";
import type { components } from "@/lib/api/generated/schema";

type AuditEventView = components["schemas"]["AuditEventView"];
type PageAuditEventView = components["schemas"]["PageAuditEventView"];

/** Three rows that cover the shapes the table must read well: a user, a system event with no actor id, and a token event with no target. */
export const auditEvents: AuditEventView[] = [
  {
    id: "01JAUD0000000000000000001",
    createdAt: "2026-12-20T09:15:00Z",
    actorType: "USER",
    actorId: "u1",
    action: "project.create",
    targetType: "project",
    targetId: "p1",
    metadata: { repoFullName: "acme/billing-api" },
    ip: "203.0.113.7",
    userAgent: "Mozilla/5.0",
  },
  {
    id: "01JAUD0000000000000000002",
    createdAt: "2026-12-20T08:02:00Z",
    actorType: "SYSTEM",
    actorId: null,
    action: "run.trigger",
    targetType: "run",
    targetId: "r9",
    metadata: {},
    ip: null,
    userAgent: null,
  },
  {
    id: "01JAUD0000000000000000003",
    createdAt: "2026-12-19T17:40:00Z",
    actorType: "TOKEN",
    actorId: "t4",
    action: "token.create",
    targetType: null,
    targetId: null,
    metadata: { scopes: ["runs:read"] },
    ip: null,
    userAgent: null,
  },
];

export const auditPage: PageAuditEventView = { items: auditEvents, nextCursor: null };

/** The fixture from `cursor` on. A cursor is the index of the first row of its page. */
function pageAfter(cursor: string | null, limit: number): PageAuditEventView {
  const start = Number(cursor ?? 0);
  const end = start + limit;
  return { items: auditEvents.slice(start, end), nextCursor: end < auditEvents.length ? String(end) : null };
}

const CSV_HEADER = "id,created_at,actor_type,actor_id,action,target_type,target_id,metadata,ip,user_agent";

/** One CSV cell: empty for null, quoted when it holds a comma, quote or line break. */
function csvCell(value: string | null): string {
  if (value === null) return "";
  return /[",\r\n]/.test(value) ? `"${value.replace(/"/g, '""')}"` : value;
}

function csvRow(event: AuditEventView): string {
  return [
    event.id,
    event.createdAt,
    event.actorType,
    event.actorId,
    event.action,
    event.targetType,
    event.targetId,
    JSON.stringify(event.metadata),
    event.ip,
    event.userAgent,
  ]
    .map(csvCell)
    .join(",");
}

/** The list and the CSV export share one URL, so the handler branches on format=csv. Tests override it. */
export const auditHandlers = [
  http.get("/api/v1/orgs/:orgId/audit", ({ params, request }) => {
    const url = new URL(request.url);
    if (url.searchParams.get("format") === "csv") {
      const body = [CSV_HEADER, ...auditEvents.map(csvRow)].join("\r\n");
      return new HttpResponse(body, {
        headers: {
          "Content-Type": "text/csv; charset=utf-8",
          "Content-Disposition": `attachment; filename="audit-${params.orgId}.csv"`,
        },
      });
    }
    const limit = Number(url.searchParams.get("limit") ?? auditEvents.length);
    return HttpResponse.json(pageAfter(url.searchParams.get("cursor"), limit));
  }),
];
