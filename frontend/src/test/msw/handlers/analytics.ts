import { http, HttpResponse } from "msw";
import type { components } from "@/lib/api/generated/schema";

type AnalyticsDay = components["schemas"]["AnalyticsDay"];
type AnalyticsResponse = components["schemas"]["AnalyticsResponse"];

const DAY_MS = 86_400_000;

/** One AnalyticsDay per UTC date from `from` to `to`, inclusive. The values follow the day's index, so they are deterministic. */
export function analyticsReport(from: string, to: string, overrides: Partial<AnalyticsResponse> = {}): AnalyticsResponse {
  const days: AnalyticsDay[] = [];
  for (let time = Date.parse(from); time <= Date.parse(to); time += DAY_MS) {
    const i = days.length;
    const runs = 3 + (i % 5);
    const failed = i % 4 === 0 ? 1 : 0;
    days.push({
      day: new Date(time).toISOString().slice(0, 10),
      runs,
      statusCounts: { SUCCESS: runs - failed, FAILED: failed },
      successRate: (runs - failed) / runs,
      p50Ms: 40_000 + i * 500,
      p95Ms: 90_000 + i * 700,
      stepP95Ms: { LINT_SPEC: 800, RUN_GENERATORS: 30_000 + i * 100 },
      breakingCount: i % 7 === 0 ? 1 : 0,
      versionsReleased: i % 3 === 0 ? 1 : 0,
    });
  }
  return { days, from, to, projectId: null, topFailureCodes: [{ code: "SPEC_INVALID", count: 2 }], ...overrides };
}

/** Answers the analytics request with the requested from/to and project, so a test sees what it asked for. */
export const analyticsHandler = http.get("/api/v1/orgs/:orgId/analytics", ({ request }) => {
  const params = new URL(request.url).searchParams;
  const projectId = params.get("projectId");
  return HttpResponse.json(
    analyticsReport(params.get("from") ?? "", params.get("to") ?? "", { projectId }),
  );
});
