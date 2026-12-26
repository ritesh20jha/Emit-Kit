import { createFileRoute, Outlet } from "@tanstack/react-router";
import { ProjectLayout } from "@/features/project-overview";
import { parseSourceSearch, selectedSourceSlug } from "@/features/spec-sources";

/**
 * One project. Its header and section tabs are shared; each section is a child route with its own URL. The source
 * is validated here, so every section below reads the same one.
 */
export const Route = createFileRoute("/_app/projects/$id")({
  validateSearch: parseSourceSearch,
  component: ProjectRoute,
});

function ProjectRoute() {
  const { id } = Route.useParams();
  const source = selectedSourceSlug(Route.useSearch());
  return (
    <ProjectLayout projectId={id} source={source}>
      <Outlet />
    </ProjectLayout>
  );
}
