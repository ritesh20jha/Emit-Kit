import { createFileRoute } from "@tanstack/react-router";
import { AcceptInvitePage } from "@/features/invites";

/** Accepts an org invite from its link. Public: outside the app shell, so a signed-out visitor can open it. */
export const Route = createFileRoute("/invite/$token")({
  component: AcceptInviteRoute,
});

function AcceptInviteRoute() {
  const { token } = Route.useParams();
  return <AcceptInvitePage token={token} />;
}
