import { createFileRoute } from "@tanstack/react-router";
import { AuditPage } from "@/features/audit";
import { parseAuditSearch } from "@/features/audit/schemas";

/** The org's audit log. The filters live in the URL, so a view can be bookmarked and survives a reload. */
export const Route = createFileRoute("/_app/orgs/$orgId/audit")({
  validateSearch: parseAuditSearch,
  component: AuditRoute,
});

function AuditRoute() {
  const { orgId } = Route.useParams();
  // The router keeps URL params the route does not declare, so the page reads only the six it owns.
  const search = parseAuditSearch({ ...Route.useSearch() });
  const navigate = Route.useNavigate();
  return (
    // Keyed by org: a switch changes only the params, and the page's data must not carry into the new org.
    <AuditPage
      key={orgId}
      orgId={orgId}
      search={search}
      onSearchChange={(next, { replace }) => void navigate({ search: next, replace })}
    />
  );
}
