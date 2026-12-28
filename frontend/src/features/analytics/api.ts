import { queryOptions } from "@tanstack/react-query";
import { toAppError } from "@/lib/api/appError";
import { api } from "@/lib/api/client";
import type { components } from "@/lib/api/generated/schema";
import { qk } from "@/lib/api/queryKeys";

export type AnalyticsResponse = components["schemas"]["AnalyticsResponse"];

/** The daily report for one org, or one of its projects, over an inclusive UTC date range. */
export function analyticsQuery(orgId: string, { projectId, from, to }: { projectId?: string; from: string; to: string }) {
  return queryOptions({
    queryKey: qk.analytics.report(orgId, projectId ?? "all", from, to),
    queryFn: async (): Promise<AnalyticsResponse> => {
      const { data, error, response } = await api.GET("/orgs/{orgId}/analytics", {
        params: { path: { orgId }, query: { projectId, from, to } },
      });
      if (!response.ok) throw toAppError(response, error);
      return data as AnalyticsResponse;
    },
  });
}
