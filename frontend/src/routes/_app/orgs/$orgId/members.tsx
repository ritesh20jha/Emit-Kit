import { createFileRoute, useNavigate } from "@tanstack/react-router";
import { MembersPage } from "@/features/members";

/** Members of an org. Everyone reads the list; admins change roles inline. */
export const Route = createFileRoute("/_app/orgs/$orgId/members")({
  component: MembersRoute,
});

function MembersRoute() {
  const { orgId } = Route.useParams();
  const navigate = useNavigate();
  // After removing yourself, this org is no longer yours to read, so the page goes to "/".
  return <MembersPage orgId={orgId} onSelfRemoved={() => void navigate({ to: "/" })} />;
}
