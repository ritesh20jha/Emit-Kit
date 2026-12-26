import { createFileRoute } from "@tanstack/react-router";
import { ProjectOverview } from "@/features/project-overview";
import { SourceGate, selectedSourceSlug } from "@/features/spec-sources";

/** The project's overview: last run, version, spec, health and recent activity. */
export const Route = createFileRoute("/_app/projects/$id/")({
  component: OverviewRoute,
});

function OverviewRoute() {
  const { id } = Route.useParams();
  const slug = selectedSourceSlug(Route.useSearch());
  return <SourceGate projectId={id} slug={slug}>{(source) => <ProjectOverview projectId={id} source={source} />}</SourceGate>;
}
