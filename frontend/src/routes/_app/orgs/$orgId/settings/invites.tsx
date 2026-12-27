import { createFileRoute } from "@tanstack/react-router";
import { InvitesPage } from "@/features/invites";

/** Pending invites of an org: send, resend and cancel. Admins only; the flag gates the page. */
export const Route = createFileRoute("/_app/orgs/$orgId/settings/invites")({
  component: InvitesRoute,
});

function InvitesRoute() {
  const { orgId } = Route.useParams();
  return <InvitesPage orgId={orgId} />;
}
