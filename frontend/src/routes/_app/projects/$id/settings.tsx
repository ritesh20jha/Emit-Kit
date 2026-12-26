import { createFileRoute, Outlet } from "@tanstack/react-router";
import { SettingsLayout } from "@/features/project-settings";
import { selectedSourceSlug } from "@/features/spec-sources";

/** The project's settings: the sub-tabs, then the section (General, or a flagged tab). */
export const Route = createFileRoute("/_app/projects/$id/settings")({
  component: SettingsRoute,
});

function SettingsRoute() {
  const { id } = Route.useParams();
  const source = selectedSourceSlug(Route.useSearch());
  return (
    <SettingsLayout projectId={id} source={source}>
      <Outlet />
    </SettingsLayout>
  );
}
