import { type UseQueryResult, useQuery } from "@tanstack/react-query";
import { projectQuery } from "@/features/projects";
import { featuresQueryOptions } from "@/lib/features";
import { DEFAULT_SOURCE } from "./source-param";
import { type SpecSource, specSourcesQuery } from "./api";

type Blocked = { status: "blocked"; query: UseQueryResult<unknown, Error> };

/**
 * Whether MULTI_SPEC is on for the project's org. Unlike useFeatureStatus, a failed request is "blocked", not "off":
 * a non-default source must not fall back to the default one while the flag is unknown.
 */
export function useMultiSpec(projectId: string): { status: "on" } | { status: "off" } | Blocked {
  const project = useQuery(projectQuery(projectId));
  const orgId = project.data?.orgId;
  const features = useQuery({ ...featuresQueryOptions(orgId ?? ""), enabled: orgId !== undefined });
  if (project.data === undefined) return { status: "blocked", query: project };
  if (features.data === undefined) return { status: "blocked", query: features };
  return { status: features.data.includes("MULTI_SPEC") ? "on" : "off" };
}

/**
 * What the URL's source resolves to. `ready` with no `source` is the default source, which sends no param.
 * `unknown` means the loaded list has no such slug. `blocked` means the answer is not known yet, or failed.
 */
export type SourceSelection =
  | { status: "ready"; slug: string; source?: SpecSource }
  | { status: "unknown" }
  | Blocked;

/** Resolves the URL's slug against the project's sources. The list is fetched only when it is needed. */
export function useSourceSelection(projectId: string, slug: string): SourceSelection {
  const flag = useMultiSpec(projectId);
  const list = useQuery({
    ...specSourcesQuery(projectId),
    enabled: slug !== DEFAULT_SOURCE && flag.status === "on",
  });
  if (slug === DEFAULT_SOURCE) return { status: "ready", slug };
  if (flag.status === "blocked") return flag;
  if (flag.status === "off") return { status: "ready", slug: DEFAULT_SOURCE };
  if (list.data === undefined) return { status: "blocked", query: list };
  const source = list.data.find((item) => item.slug === slug);
  if (source) return { status: "ready", slug, source };
  // A source added a moment ago may be missing from the cached list, so wait for a refetch before saying it is unknown.
  if (list.isFetching) return { status: "blocked", query: list };
  return { status: "unknown" };
}
