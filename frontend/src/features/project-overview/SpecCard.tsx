import { useQuery } from "@tanstack/react-query";
import { type ProjectDetail, QueryBody, Panel } from "@/features/projects";
import type { SpecSource } from "@/features/spec-sources";
import { recentRunsQuery, runQuery } from "./api";

/**
 * The spec's path and branch, or its URL for a URL source, and the lint counts of the last run. `source` is the
 * selected spec source; without one, the default source's path and branch.
 */
export function SpecCard({ project, source }: { project: ProjectDetail; source?: SpecSource }) {
  const runs = useQuery(recentRunsQuery(project.id, source?.id));
  return (
    <Panel title="Spec">
      <dl className="grid grid-cols-[max-content_1fr] items-center gap-x-6 gap-y-2 text-sm">
        {source?.kind === "URL" ? (
          <>
            <dt className="text-fg-muted">URL</dt>
            <dd className="min-w-0 break-all font-mono text-fg">{source.url}</dd>
          </>
        ) : (
          <>
            <dt className="text-fg-muted">Path</dt>
            <dd className="break-all font-mono text-fg">{source ? source.specPath : project.specPath}</dd>
            <dt className="text-fg-muted">Branch</dt>
            <dd className="font-mono text-fg">{project.defaultBranch}</dd>
          </>
        )}
        <dt className="text-fg-muted">Lint</dt>
        <dd>
          <QueryBody query={runs} label="the lint counts" noAccess="view this project">
            {({ items: [last] }) => (last ? <LintOf runId={last.id} /> : <span className="text-fg-muted">No runs yet</span>)}
          </QueryBody>
        </dd>
      </dl>
    </Panel>
  );
}

/** The lint counts of a run. The backend reports zeros when lint never ran, so counts show only once the step has finished. */
function LintOf({ runId }: { runId: string }) {
  const run = useQuery(runQuery(runId));
  return (
    <QueryBody query={run} label="the lint counts" noAccess="view this project">
      {({ lint: { errors, warnings, infos }, steps }) => {
        const status = steps.find((step) => step.name === "LINT_SPEC")?.status;
        if (status === "DONE" || status === "FAILED") {
          return <span className="text-fg">{`${plural(errors, "error")} · ${plural(warnings, "warning")} · ${infos} info`}</span>;
        }
        return <span className="text-fg-muted">{status === "SKIPPED" ? "Lint did not run" : "Not linted yet"}</span>;
      }}
    </QueryBody>
  );
}

const plural = (count: number, word: string) => `${count} ${word}${count === 1 ? "" : "s"}`;
