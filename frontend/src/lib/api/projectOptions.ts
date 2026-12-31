import { queryOptions } from "@tanstack/react-query";
import { toAppError } from "@/lib/api/appError";
import { api } from "@/lib/api/client";
import type { components } from "@/lib/api/generated/schema";
import { qk } from "@/lib/api/queryKeys";

type PageProjectSummary = components["schemas"]["PageProjectSummary"];
type ProjectSummary = components["schemas"]["ProjectSummary"];

/** Every project of the org, for a picker. Follows nextCursor, so a project past the first page is offered too. */
export function projectOptionsQuery(orgId: string) {
  return queryOptions({
    queryKey: qk.projects.options(orgId),
    queryFn: async (): Promise<ProjectSummary[]> => {
      const projects: ProjectSummary[] = [];
      let cursor: string | undefined;
      do {
        const { data, error, response } = await api.GET("/orgs/{orgId}/projects", {
          params: { path: { orgId }, query: { limit: 100, cursor } },
        });
        if (!response.ok) throw toAppError(response, error);
        const page = data as PageProjectSummary;
        projects.push(...page.items);
        cursor = page.nextCursor ?? undefined;
      } while (cursor !== undefined);
      return projects;
    },
  });
}
