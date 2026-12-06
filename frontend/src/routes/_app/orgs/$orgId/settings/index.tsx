import { createFileRoute } from "@tanstack/react-router";
import { OrgSettings } from "@/features/orgs";

/** General: org details and the GitHub re-sync. */
export const Route = createFileRoute("/_app/orgs/$orgId/settings/")({
  component: SettingsGeneralRoute,
});

function SettingsGeneralRoute() {
  const { orgId } = Route.useParams();
  return <OrgSettings orgId={orgId} />;
}
