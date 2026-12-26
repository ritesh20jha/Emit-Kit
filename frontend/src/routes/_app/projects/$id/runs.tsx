import { createFileRoute } from "@tanstack/react-router";
import { parseRunSearch, RunsPage } from "@/features/runs";
import { SourceGate, selectedSourceSlug } from "@/features/spec-sources";

/** The project's runs, newest first. Filters and the page cursor live in the URL, so a view can be bookmarked and survives a reload. */
export const Route = createFileRoute("/_app/projects/$id/runs")({
  validateSearch: parseRunSearch,
  component: RunsRoute,
});

function RunsRoute() {
  const { id } = Route.useParams();
  const search = Route.useSearch();
  const navigate = Route.useNavigate();
  return (
    <SourceGate projectId={id} slug={selectedSourceSlug(search)}>
      {(source) => (
        <RunsPage
          projectId={id}
          specSourceId={source?.id}
          search={search}
          // Every search write keeps the source, so a filter, a page or Clear filters does not reset it.
          onSearchChange={(next) => void navigate({ search: { ...next, source: search.source } })}
        />
      )}
    </SourceGate>
  );
}
