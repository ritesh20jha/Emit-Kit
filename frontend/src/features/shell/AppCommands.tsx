import { type QueryClient, useQueryClient } from "@tanstack/react-query";
import { useNavigate, useRouterState } from "@tanstack/react-router";
import { useCallback, useMemo, useSyncExternalStore } from "react";
import { lookupSource, parseSourceSearch, type SourceLookup, selectedSourceSlug, type SpecSource, withSource } from "@/features/spec-sources";
import { AppError, toAppError } from "@/lib/api/appError";
import { api } from "@/lib/api/client";
import type { components } from "@/lib/api/generated/schema";
import { qk } from "@/lib/api/queryKeys";
import { usePermission } from "@/lib/auth/permissions";
import { type Command, toast, useCommands, useShortcut } from "@/ui";

type OrgMembership = components["schemas"]["OrgMembership"];
type ProjectDetail = components["schemas"]["ProjectDetail"];
type ProjectSummary = components["schemas"]["ProjectSummary"];
type PageProjectSummary = components["schemas"]["PageProjectSummary"];

interface CachedProjects {
  /** The projects of the current org that the cache holds. */
  projects: ProjectSummary[];
  /** The org of the open project, when the cache says which one it is. */
  projectOrgId?: string;
  /** What the URL's source names, from the cached flags and source list. */
  source: SourceLookup;
}

/** A project page's route id: the project layout or one of its children, with or without the pathless /_app parent. */
const PROJECT_ROUTE = /(^|\/)projects\/\$id(\/|$)/;

/** The source slug the URL selects on a project page. The default elsewhere, where it does not matter. */
function useRouteSourceSlug(): string {
  return useRouterState({
    select: (state) => selectedSourceSlug(parseSourceSearch(state.location.search)),
  });
}

/** The id of the project on a /projects/$id page, or undefined elsewhere. */
function useRouteProjectId(): string | undefined {
  return useRouterState({
    select: (state) => {
      for (const match of [...state.matches].reverse()) {
        // The typed router knows no project routes yet, so the route id is matched as a plain string. Real ids
        // carry the pathless layout first (/_app/projects/$id/...), so the segment is matched anywhere in the id.
        const routeId: string = match.routeId;
        if (PROJECT_ROUTE.test(routeId)) {
          const id = (match.params as { id?: unknown }).id;
          return typeof id === "string" ? id : undefined;
        }
      }
      return undefined;
    },
  });
}

/** The source a slug names, from the cached flags of the project's org and the cached source list of the project. */
function readSource(queryClient: QueryClient, slug: string, projectId?: string, projectOrgId?: string): SourceLookup {
  const flags = projectOrgId === undefined ? undefined : queryClient.getQueryData<string[]>(qk.features(projectOrgId));
  const sources = projectId === undefined ? undefined : queryClient.getQueryData<SpecSource[]>(qk.projects.specSources(projectId));
  return lookupSource(slug, flags?.includes("MULTI_SPEC"), sources);
}

/** Reads the cache only, so it never fetches. The project's org is never guessed: it is undefined unless the cache says. */
function readCachedProjects(queryClient: QueryClient, slug: string, orgId?: string, projectId?: string): CachedProjects {
  if (orgId === undefined) return { projects: [], source: readSource(queryClient, slug, projectId) };
  // A partial key: `{}` matches every cached filter of this org's project lists.
  const byId = new Map<string, ProjectSummary>();
  for (const [, page] of queryClient.getQueriesData<PageProjectSummary>({ queryKey: qk.projects.list(orgId) })) {
    for (const project of page?.items ?? []) byId.set(project.id, project);
  }
  const detail = projectId === undefined ? undefined : queryClient.getQueryData<ProjectDetail>(qk.projects.one(projectId));
  const listed = projectId !== undefined && byId.has(projectId);
  const projectOrgId = detail?.orgId ?? (listed ? orgId : undefined);
  return { projects: [...byId.values()], projectOrgId, source: readSource(queryClient, slug, projectId, projectOrgId) };
}

/**
 * The cached projects, re-read whenever the cache changes, so a list that loads while the palette is mounted
 * still appears in it. The snapshot is a string, so React re-renders only when the projects actually change.
 */
function useCachedProjects(orgId: string | undefined, projectId: string | undefined, slug: string): CachedProjects {
  const queryClient = useQueryClient();
  // Stable, so React subscribes once rather than on every render.
  const subscribe = useCallback((notify: () => void) => queryClient.getQueryCache().subscribe(notify), [queryClient]);
  const getSnapshot = useCallback(
    () => JSON.stringify(readCachedProjects(queryClient, slug, orgId, projectId)),
    [queryClient, slug, orgId, projectId],
  );
  const snapshot = useSyncExternalStore(subscribe, getSnapshot);
  return useMemo(() => JSON.parse(snapshot) as CachedProjects, [snapshot]);
}

/** Starts a run of the project and resolves to its id. Without a source id, the run is the default source's. */
async function startRun(projectId: string, dryRun: boolean, specSourceId?: string): Promise<string> {
  const { data, error, response } = await api.POST("/projects/{id}/runs", {
    params: { path: { id: projectId } },
    body: specSourceId === undefined ? { dryRun } : { dryRun, specSourceId },
  });
  if (!response.ok || data === undefined) throw toAppError(response, error);
  return data.id;
}

interface AppCommandsProps {
  orgs: OrgMembership[];
  /** The org the shell shows: the one in the URL, or the default one. */
  currentOrgId?: string;
}

/**
 * Registers the shell's commands with the palette and binds its shortcuts. Project actions appear only on a project
 * page whose org the cache knows, and only for the permissions the user holds in that org.
 */
export function AppCommands({ orgs, currentOrgId }: AppCommandsProps) {
  const navigate = useNavigate();
  const projectId = useRouteProjectId();
  const slug = useRouteSourceSlug();
  const { projects, projectOrgId, source } = useCachedProjects(currentOrgId, projectId, slug);
  // Hooks cannot be skipped by a condition, so they run for "" when the project's org is unknown. No membership has
  // that id, so both checks are false and the actions stay hidden.
  const canTrigger = usePermission("RUN_TRIGGER", projectOrgId ?? "");
  const canViewSpec = usePermission("SPEC_VIEW", projectOrgId ?? "");

  // Org and project routes arrive with WEB-04 to WEB-07, so the typed router does not know these paths yet.
  const go = (to: string) => void navigate({ to: to as "/" });
  // A project page link keeps the URL's source. The default source leaves ?source= out.
  const goKeepingSource = (to: string) => {
    const link = withSource(to, slug);
    void navigate({ to: link.to as "/", search: link.search });
  };
  // A run starts on the source the URL names. Only a resolved source can run, so the run commands wait for the cache.
  const runnable = source.status === "default" || source.status === "found";
  const specSourceId = source.status === "found" ? source.source.id : undefined;
  const runAndOpen = (dryRun: boolean) => {
    if (projectId === undefined) return;
    // Only a failed start is reported. A rejected navigation must not claim the run did not start.
    startRun(projectId, dryRun, specSourceId).then(
      (runId) => navigate({ to: `/runs/${runId}` as "/" }),
      (error: unknown) =>
        toast.error(error instanceof AppError ? error : { message: "The run could not start. Try again." }),
    );
  };

  const commands: Command[] = [];
  if (currentOrgId !== undefined) {
    commands.push(
      { id: "go-projects", group: "Go to", label: "Projects", shortcut: "g p", run: () => go(`/orgs/${currentOrgId}`) },
      { id: "go-members", group: "Go to", label: "Members", run: () => go(`/orgs/${currentOrgId}/members`) },
      { id: "go-settings", group: "Go to", label: "Settings", run: () => go(`/orgs/${currentOrgId}/settings`) },
    );
  }
  for (const project of projects) {
    commands.push({
      id: `project-${project.id}`,
      group: "Go to",
      label: project.repoFullName,
      keywords: ["project", project.repoFullName],
      run: () => go(`/projects/${project.id}`),
    });
  }
  if (projectId !== undefined) {
    commands.push({ id: "go-runs", group: "Go to", label: "Runs", shortcut: "g r", run: () => goKeepingSource(`/projects/${projectId}/runs`) });
    if (canTrigger && runnable) {
      commands.push(
        { id: "trigger-run", group: "Actions", label: "Trigger run", run: () => runAndOpen(false) },
        { id: "dry-run", group: "Actions", label: "Dry run", run: () => runAndOpen(true) },
      );
    }
    if (canViewSpec) {
      commands.push({ id: "open-editor", group: "Actions", label: "Open editor", run: () => goKeepingSource(`/projects/${projectId}/editor`) });
    }
  }
  for (const org of orgs) {
    if (org.orgId === currentOrgId) continue;
    commands.push({ id: `switch-${org.orgId}`, group: "Org", label: `Switch to ${org.name}`, run: () => go(`/orgs/${org.orgId}`) });
  }

  useCommands(commands, [orgs, currentOrgId, projects, projectId, canTrigger, canViewSpec, navigate, slug, source]);

  useShortcut("g p", () => {
    if (currentOrgId !== undefined) go(`/orgs/${currentOrgId}`);
  });
  useShortcut("g r", () => {
    if (projectId !== undefined) goKeepingSource(`/projects/${projectId}/runs`);
  });
  // Pages mark their search box with data-search. Without one, the key does nothing.
  useShortcut("/", () => document.querySelector<HTMLElement>("[data-search]")?.focus());

  return null;
}
