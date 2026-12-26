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

/**
 * What a slug names. `pending` means the flag or the list is not known yet, so the answer is not known either.
 */
export type SourceLookup =
  | { status: "default" }
  | { status: "found"; source: SpecSource }
  | { status: "missing" }
  | { status: "pending" };

/**
 * Resolves a slug against the flag and the source list. The default source needs neither. Without MULTI_SPEC every slug
 * is the default. Otherwise the list must hold the slug. `multiSpec` and `sources` are undefined until they are known.
 */
export function lookupSource(slug: string, multiSpec: boolean | undefined, sources: SpecSource[] | undefined): SourceLookup {
  if (slug === DEFAULT_SOURCE) return { status: "default" };
  if (multiSpec === undefined) return { status: "pending" };
  if (!multiSpec) return { status: "default" };
  if (sources === undefined) return { status: "pending" };
  const source = sources.find((item) => item.slug === slug);
  return source ? { status: "found", source } : { status: "missing" };
}

/** Resolves the URL's slug against the project's sources. The list is fetched only when it is needed. */
export function useSourceSelection(projectId: string, slug: string): SourceSelection {
  const flag = useMultiSpec(projectId);
  const list = useQuery({
    ...specSourcesQuery(projectId),
    enabled: slug !== DEFAULT_SOURCE && flag.status === "on",
  });
  const lookup = lookupSource(slug, flag.status === "blocked" ? undefined : flag.status === "on", list.data);
  if (lookup.status === "default") return { status: "ready", slug: DEFAULT_SOURCE };
  if (lookup.status === "found") return { status: "ready", slug, source: lookup.source };
  if (lookup.status === "pending") return flag.status === "blocked" ? flag : { status: "blocked", query: list };
  // A source added a moment ago may be missing from the cached list, so wait for a refetch before saying it is unknown.
  if (list.isFetching) return { status: "blocked", query: list };
  return { status: "unknown" };
}
