import { useQuery } from "@tanstack/react-query";
import { DownloadCloud } from "lucide-react";
import { lazy, Suspense, useRef } from "react";
import { projectQuery, QueryBody } from "@/features/projects";
import type { SpecSource } from "@/features/spec-sources";
import { AppError } from "@/lib/api/appError";
import { usePermission } from "@/lib/auth/permissions";
import { Button, EmptyState, Skeleton } from "@/ui";
import { type SpecResponse, specQuery, useStartRun } from "./api";
import type { CodeEditorHandle } from "./CodeEditor";
import { ProblemsPanel } from "./ProblemsPanel";
import { useProblems } from "./problems";

const CodeEditor = lazy(() => import("./CodeEditor"));

/**
 * A spec fetched from a URL. It cannot be edited here. The note says where it comes from, and Run fetches it again.
 */
export function UrlSpecView({ projectId, source }: { projectId: string; source: SpecSource }) {
  const project = useQuery(projectQuery(projectId));
  const canRun = usePermission("RUN_TRIGGER", project.data?.orgId ?? "");
  const spec = useQuery(specQuery(projectId, source.id));
  const startRun = useStartRun(projectId, source.id);
  // A spec that was never fetched is not an error here: the first run fetches it.
  const notFetched = spec.error instanceof AppError && spec.error.code === "SPEC_NOT_FOUND";

  return (
    <div className="flex flex-col gap-4">
      <div className="flex flex-wrap items-center gap-3 text-sm">
        <span className="min-w-0 break-all text-fg-muted">{`This spec is fetched from ${source.url ?? ""}`}</span>
        {canRun && (
          <Button size="sm" loading={startRun.isPending} onClick={() => startRun.mutate(false)}>
            Run
          </Button>
        )}
      </div>
      {notFetched ? (
        <EmptyState icon={DownloadCloud} title="Nothing fetched yet" description="Run this source to fetch its spec." />
      ) : (
        <QueryBody query={spec} label="the spec" noAccess="view this spec">
          {(loaded) => <ReadOnlySpec loaded={loaded} />}
        </QueryBody>
      )}
    </div>
  );
}

/** The fetched spec in a read-only editor, with its problems beside it. Keyed by sha, so a refetched spec shows. */
function ReadOnlySpec({ loaded }: { loaded: SpecResponse }) {
  const editor = useRef<CodeEditorHandle>(null);
  const problems = useProblems(loaded.content);
  return (
    <div className="grid gap-4 md:grid-cols-[minmax(0,1fr)_18rem]">
      <div className="h-[60vh] min-h-72 overflow-hidden rounded-card border border-border">
        <Suspense fallback={<Skeleton className="h-full" />}>
          <CodeEditor
            key={loaded.sha}
            ref={editor}
            initialText={loaded.content}
            format={loaded.format}
            problems={problems.problems}
            readOnly
            onChange={() => {}}
            onSave={() => {}}
          />
        </Suspense>
      </div>
      <ProblemsPanel view={problems} onJump={(line) => editor.current?.jumpTo(line)} />
    </div>
  );
}
