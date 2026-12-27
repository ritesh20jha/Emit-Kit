import { createFileRoute } from "@tanstack/react-router";
import { TokensPage } from "@/features/tokens";

/** API tokens: list, create and revoke. Rendered inside the settings layout. */
export const Route = createFileRoute("/_app/orgs/$orgId/settings/tokens")({
  component: TokensRoute,
});

function TokensRoute() {
  const { orgId } = Route.useParams();
  // Keyed by org: a switch changes only the params, and the page's data and state must not carry into the new org.
  return <TokensPage key={orgId} orgId={orgId} />;
}
