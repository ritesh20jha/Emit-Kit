import { useQuery } from "@tanstack/react-query";
import { useNavigate } from "@tanstack/react-router";
import { type ReactNode, useEffect } from "react";
import { projectQuery } from "@/features/projects";
import {
  DEFAULT_SOURCE,
  SourceSwitcher,
  switchSource,
  useSourceSelection,
  withSource,
} from "@/features/spec-sources";
import { Breadcrumbs, type RouteTab, RouteTabs, Skeleton } from "@/ui";

/** The project's sections. Each is a route, so it has its own link and survives a refresh. Each keeps the source. */
function projectTabs(projectId: string, slug: string): RouteTab[] {
  const base = `/projects/${projectId}`;
  const tab = (to: string, label: string) => ({ ...withSource(to, slug), label });
  return [
    tab(base, "Overview"),
    tab(`${base}/runs`, "Runs"),
    tab(`${base}/editor`, "Editor"),
    tab(`${base}/diff`, "Diff"),
    tab(`${base}/config`, "Config"),
    tab(`${base}/versions`, "Versions"),
    tab(`${base}/settings`, "Settings"),
  ];
}

/**
 * The header every project page shares: breadcrumbs, the repository, the source switcher and the section tabs. The
 * page goes below. `source` is the slug from the URL.
 */
export function ProjectLayout({ projectId, source, children }: { projectId: string; source: string; children: ReactNode }) {
  const query = useQuery(projectQuery(projectId));
  const project = query.data;
  const selection = useSourceSelection(projectId, source);
  const navigate = useNavigate({ from: "/projects/$id" });

  // A slug the project does not have: the URL moves to the default source.
  useEffect(() => {
    if (selection.status === "unknown") {
      void navigate({ search: (prev) => switchSource(prev, DEFAULT_SOURCE), replace: true });
    }
  }, [selection.status, navigate]);

  // The slug the tabs and the switcher carry. While the answer is not known, that is the one the URL asks for.
  const carried = selection.status === "ready" ? selection.slug : selection.status === "blocked" ? source : DEFAULT_SOURCE;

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
            onChange={(slug) => void navigate({ search: (prev) => switchSource(prev, slug) })}
          />
        </div>
        <RouteTabs tabs={projectTabs(projectId, carried)} />
      </div>
      {children}
    </div>
  );
}
