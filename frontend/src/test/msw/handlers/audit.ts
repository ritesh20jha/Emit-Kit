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

/** The audit list, answered with the fixture page. Tests override it to change the response. */
export const auditHandlers = [http.get("/api/v1/orgs/:orgId/audit", () => HttpResponse.json(auditPage))];
