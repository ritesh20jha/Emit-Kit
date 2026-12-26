import { createFileRoute } from "@tanstack/react-router";
import { lazy, Suspense } from "react";
import { parseDiffSearch } from "@/features/spec-diff/schemas";
import { SourceGate, selectedSourceSlug } from "@/features/spec-sources";
import { Skeleton } from "@/ui";

// The page loads on first visit, so the diff code is not in the project shell's bundle.
const SpecDiffPage = lazy(() => import("@/features/spec-diff").then((module) => ({ default: module.SpecDiffPage })));

/** The changes between two saved versions of the spec. The versions are in the URL, so a comparison can be bookmarked. */
export const Route = createFileRoute("/_app/projects/$id/diff")({
  validateSearch: parseDiffSearch,
  component: DiffRoute,
});

function DiffRoute() {
  const { id } = Route.useParams();
  const search = Route.useSearch();
  const navigate = Route.useNavigate();
  return (
    <SourceGate projectId={id} slug={selectedSourceSlug(search)}>
      {(source) => (
        <Suspense fallback={<Skeleton className="h-48" />}>
          {/* A new version keeps the source the comparison is of. */}
          <SpecDiffPage
            projectId={id}
            specSourceId={source?.id}
            search={search}
            onSearchChange={(next) => void navigate({ search: { ...next, source: search.source } })}
          />
        </Suspense>
      )}
    </SourceGate>
  );
}
