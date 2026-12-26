import { useQuery } from "@tanstack/react-query";
import { useNavigate } from "@tanstack/react-router";
import { type ReactNode, useEffect } from "react";
import { projectQuery } from "@/features/projects";
import {
  DEFAULT_SOURCE,
  SourceSwitcher,
  type SourceSelection,
  switchSource,
  useSourceSelection,
  withSource,
} from "@/features/spec-sources";
import { Breadcrumbs, type RouteTab, RouteTabs, Skeleton } from "@/ui";

/** The project's sections. Each is a route, so it has its own link and survives a refresh. Each keeps the source. */
function projectTabs(projectId: string, slug: string): RouteTab[] {
  const base = `/projects/${projectId}`;
  const tab = (to: string, label: string, alsoActiveAt?: string[]) => ({ ...withSource(to, slug), label, alsoActiveAt });
  return [
    tab(base, "Overview"),
    tab(`${base}/runs`, "Runs"),
    tab(`${base}/editor`, "Editor"),
    tab(`${base}/diff`, "Diff"),
    tab(`${base}/config`, "Config"),
    tab(`${base}/versions`, "Versions"),
    // Settings sub-pages keep this tab current. /publishing is listed now so PUB-08 does not touch this file.
    tab(`${base}/settings`, "Settings", [`${base}/settings/sources`, `${base}/settings/publishing`]),
  ];
}

/**
 * The slug the header carries: the selection's own when ready. Otherwise the URL's, because the page may still show
 * that source (a dirty editor keeps it while the list no longer has it), so the header must not name another one.
 */
function carriedSlug(selection: SourceSelection, urlSlug: string): string {
  return selection.status === "ready" ? selection.slug : urlSlug;
}

/**
 * The header every project page shares: breadcrumbs, the repository, the source switcher and the section tabs. The
 * page goes below. `source` is the slug from the URL.
 */
export function ProjectLayout({
  projectId,
  source,
  children,
}: {
  projectId: string;
  source: string;
  children: ReactNode;
}) {
  const query = useQuery(projectQuery(projectId));
  const project = query.data;
  const selection = useSourceSelection(projectId, source);
  const navigate = useNavigate();

  // A slug the project does not have: the URL moves to the default source.
  useEffect(() => {
    if (selection.status === "unknown") {
      void navigate({ to: ".", search: (prev) => switchSource(prev, DEFAULT_SOURCE), replace: true });
    }
  }, [selection.status, navigate]);

  // The slug the tabs and the switcher carry.
  const carried = carriedSlug(selection, source);

  return (
    <div className="flex flex-col gap-6">
      <div className="flex flex-col gap-3">
        <Breadcrumbs
          items={project ? [{ label: "Projects", to: `/orgs/${project.orgId}` }, { label: project.repoFullName }] : [{ label: "Project" }]}
        />
        <div className="flex flex-wrap items-center gap-3">
          {query.isPending ? (
            <Skeleton className="h-7 w-72" />
          ) : (
            <h1 className="break-all font-mono text-2xl font-semibold text-fg">{project?.repoFullName ?? "Project"}</h1>
          )}
          <SourceSwitcher
            projectId={projectId}
            value={carried}
            onChange={(slug) => void navigate({ to: ".", search: (prev) => switchSource(prev, slug) })}
          />
        </div>
        <RouteTabs tabs={projectTabs(projectId, carried)} />
      </div>
      {children}
    </div>
  );
}
