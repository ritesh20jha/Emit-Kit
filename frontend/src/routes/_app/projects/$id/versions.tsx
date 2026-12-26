import { createFileRoute } from "@tanstack/react-router";
import { SourceGate, selectedSourceSlug } from "@/features/spec-sources";
import { VersionsList } from "@/features/versions";

/** The project's version history, newest first. */
export const Route = createFileRoute("/_app/projects/$id/versions")({
  component: VersionsRoute,
});

function VersionsRoute() {
  const { id } = Route.useParams();
  const slug = selectedSourceSlug(Route.useSearch());
  return (
    <SourceGate projectId={id} slug={slug}>
      {(source) => <VersionsList projectId={id} specSourceId={source?.id} />}
    </SourceGate>
  );
}
