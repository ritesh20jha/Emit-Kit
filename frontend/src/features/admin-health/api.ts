import { queryOptions } from "@tanstack/react-query";
import { toAppError } from "@/lib/api/appError";
import { api } from "@/lib/api/client";
import type { components } from "@/lib/api/generated/schema";
import { qk } from "@/lib/api/queryKeys";

export type HealthResponse = components["schemas"]["HealthResponse"];

/** The queue whose messages have failed for good. The health page lists it last and flags it when it is not empty. */
export const DLQ_QUEUE = "generation.dlq";

/**
 * The platform health snapshot that feeds every panel. It refreshes every 10 s while the tab is visible, and stops in
 * the background so an idle operator tab does not poll.
 */
export const healthQuery = queryOptions({
  queryKey: qk.admin.health,
  queryFn: async (): Promise<HealthResponse> => {
    const { data, error, response } = await api.GET("/admin/health");
    if (!response.ok || data === undefined) throw toAppError(response, error);
    return data;
  },
  refetchInterval: 10_000,
  refetchIntervalInBackground: false,
});
