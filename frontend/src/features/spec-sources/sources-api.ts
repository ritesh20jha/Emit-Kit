import { useMutation, useQueryClient } from "@tanstack/react-query";
import { toAppError } from "@/lib/api/appError";
import { api } from "@/lib/api/client";
import type { components } from "@/lib/api/generated/schema";
import { qk } from "@/lib/api/queryKeys";
import type { SpecSource } from "./api";

export type CreateSpecSourceRequest = components["schemas"]["CreateSpecSourceRequest"];
export type UpdateSpecSourceRequest = components["schemas"]["UpdateSpecSourceRequest"];

/**
 * Adds a source. The project is read again when it settles, which refreshes the list (it sits under the project's
 * key). The promise is returned so the caller closes its dialog after the refresh. gcTime 0 drops the request,
 * which may hold a header, once nothing observes it.
 */
export function useCreateSpecSource(projectId: string) {
  const queryClient = useQueryClient();
  return useMutation({
    mutationFn: async (body: CreateSpecSourceRequest): Promise<SpecSource> => {
      const { data, error, response } = await api.POST("/projects/{id}/spec-sources", {
        params: { path: { id: projectId } },
        body,
      });
      if (!response.ok) throw toAppError(response, error);
      return data as SpecSource;
    },
    gcTime: 0,
    onSuccess: () => queryClient.invalidateQueries({ queryKey: qk.projects.one(projectId) }),
  });
}

/** Edits a source's name, suffix, and path or URL and header. Slug and kind are not in the body. Same refresh as create. */
export function useUpdateSpecSource(sid: string, projectId: string) {
  const queryClient = useQueryClient();
  return useMutation({
    mutationFn: async (body: UpdateSpecSourceRequest): Promise<SpecSource> => {
      const { data, error, response } = await api.PATCH("/spec-sources/{sid}", {
        params: { path: { sid } },
        body,
      });
      if (!response.ok) throw toAppError(response, error);
      return data as SpecSource;
    },
    gcTime: 0,
    onSuccess: () => queryClient.invalidateQueries({ queryKey: qk.projects.one(projectId) }),
  });
}
