import { queryOptions } from "@tanstack/react-query";
import { toAppError } from "@/lib/api/appError";
import { api } from "@/lib/api/client";
import type { components } from "@/lib/api/generated/schema";
import { qk } from "@/lib/api/queryKeys";

export type SnapshotSummary = components["schemas"]["SnapshotSummary"];
export type SpecDiff = components["schemas"]["SpecDiff"];
export type OpRef = components["schemas"]["OpRef"];
export type Change = components["schemas"]["Change"];
export type ChangeKind = components["schemas"]["ChangeKind"];

/** The saved versions of one spec source, newest first. */
export function snapshotsQuery(projectId: string, specSourceId?: string) {
  return queryOptions({
    queryKey: qk.projects.snapshots(projectId, specSourceId),
    queryFn: async (): Promise<SnapshotSummary[]> => {
      const { data, error, response } = await api.GET("/projects/{id}/spec/snapshots", {
        params: { path: { id: projectId }, query: { specSource: specSourceId } },
      });
      if (!response.ok) throw toAppError(response, error);
      return data as SnapshotSummary[];
    },
  });
}

/** What changed between two saved versions of one spec source. `from` is the older one and `to` the newer. */
export function specDiffQuery(projectId: string, from: string, to: string, specSourceId?: string) {
  return queryOptions({
    queryKey: qk.projects.specDiff(projectId, from, to, specSourceId),
    queryFn: async (): Promise<SpecDiff> => {
      const { data, error, response } = await api.GET("/projects/{id}/spec/diff", {
        params: { path: { id: projectId }, query: { from, to, specSource: specSourceId } },
      });
      if (!response.ok) throw toAppError(response, error);
      return data as SpecDiff;
    },
  });
}
