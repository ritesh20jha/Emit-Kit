import { createFileRoute, Outlet } from "@tanstack/react-router";
import { SettingsLayout } from "@/features/orgs";

/** The org Settings header, its sub-nav and the section below (General, or a flagged tab). */
export const Route = createFileRoute("/_app/orgs/$orgId/settings")({
  component: SettingsRoute,
});

function SettingsRoute() {
  const { orgId } = Route.useParams();
  return (
    <SettingsLayout orgId={orgId}>
      <Outlet />
    </SettingsLayout>
  );
}
