import { queryOptions } from "@tanstack/react-query";
import { toAppError } from "@/lib/api/appError";
import { api } from "@/lib/api/client";
import { qk } from "@/lib/api/queryKeys";
import type { components } from "@/lib/api/generated/schema";

/** One spec source of a project: the default repository file, or a file, repository path or URL added later. */
export type SpecSource = components["schemas"]["SpecSourceView"];

/** The project's spec sources, the default first. The list is ungated, so it is safe to fetch with the flag off. */
export function specSourcesQuery(projectId: string) {
  return queryOptions({
    queryKey: qk.projects.specSources(projectId),
    queryFn: async (): Promise<SpecSource[]> => {
      const { data, error, response } = await api.GET("/projects/{id}/spec-sources", {
        params: { path: { id: projectId } },
      });
      if (!response.ok) throw toAppError(response, error);
      return data as SpecSource[];
    },
  });
}
