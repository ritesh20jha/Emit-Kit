import { queryOptions, useMutation, useQueryClient } from "@tanstack/react-query";
import { toAppError } from "@/lib/api/appError";
import { api } from "@/lib/api/client";
import type { components } from "@/lib/api/generated/schema";
import { qk } from "@/lib/api/queryKeys";
import type { SpecSource } from "./api";

export type CreateSpecSourceRequest = components["schemas"]["CreateSpecSourceRequest"];
export type UpdateSpecSourceRequest = components["schemas"]["UpdateSpecSourceRequest"];
export type SpecSourceUsage = components["schemas"]["SpecSourceUsage"];

/**
 * Adds a source. On success the project is read again, which refreshes the list (it sits under the project's key).
 * The promise is returned so the caller closes its dialog after the refresh. gcTime 0 drops the request, which may
 * hold a header, once nothing observes it.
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

/**
 * Edits a source's name, suffix, and path or URL and header. Slug and kind are not in the body. Same refresh as create.
 * The project's cached specs are dropped first, because an inactive editor would otherwise reopen the file at the old
 * path. The refetch reads the file at the new path.
 */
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
    onSuccess: () => {
      queryClient.removeQueries({ queryKey: qk.projects.spec(projectId), type: "inactive" });
      return queryClient.invalidateQueries({ queryKey: qk.projects.one(projectId) });
    },
  });
}

/**
 * Removes a source with its runs and versions. The server refuses the default source and a source with runs in
 * progress (409, with a message the dialog shows). The promise resolves true when the source was removed, and false
 * on a 404: the source is already gone, or the flag is off or the user has no access. On success the project is read
 * again, as for create and update.
 */
export function useDeleteSpecSource(sid: string, projectId: string) {
  const queryClient = useQueryClient();
  return useMutation({
    mutationFn: async (): Promise<boolean> => {
      const { error, response } = await api.DELETE("/spec-sources/{sid}", {
        params: { path: { sid }, query: { confirm: true } },
      });
      if (response.status === 404) return false;
      if (!response.ok) throw toAppError(response, error);
      return true;
    },
    onSuccess: () => queryClient.invalidateQueries({ queryKey: qk.projects.one(projectId) }),
  });
}

/**
 * How many runs and versions a source has. Read fresh each time: nothing is kept once the reader is gone, so a
 * reopened dialog never shows an older count. A window focus does not read it again, because it is read on open.
 */
export function specSourceUsageQuery(sid: string) {
  return queryOptions({
    queryKey: qk.specSourceUsage(sid),
    queryFn: async (): Promise<SpecSourceUsage> => {
      const { data, error, response } = await api.GET("/spec-sources/{sid}/usage", {
        params: { path: { sid } },
      });
      if (!response.ok) throw toAppError(response, error);
      return data as SpecSourceUsage;
    },
    staleTime: 0,
    gcTime: 0,
    refetchOnWindowFocus: false,
  });
}
