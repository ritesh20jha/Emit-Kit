import { createFileRoute, notFound, useRouter } from "@tanstack/react-router";
import { AnalyticsPage } from "@/features/analytics";
import { validateSearch } from "@/features/analytics/range";
import { featuresQueryOptions } from "@/lib/features";
import { failureFeedback } from "@/lib/api/appError";
import { ErrorState } from "@/ui";

/** Run analytics for one org. The page is behind the ANALYTICS flag, and its range and project live in the URL. */
export const Route = createFileRoute("/_app/orgs/$orgId/analytics")({
  validateSearch,
  beforeLoad: async ({ context, params }) => {
    const features = await context.queryClient.ensureQueryData(featuresQueryOptions(params.orgId));
    if (!features.includes("ANALYTICS")) throw notFound();
  },
  errorComponent: AnalyticsError,
  component: AnalyticsRoute,
});

function AnalyticsRoute() {
  const { orgId } = Route.useParams();
  const search = Route.useSearch();
  const navigate = Route.useNavigate();
  return (
    // Keyed by org: a switch changes only the params, so a filter from the last org does not carry over.
    <AnalyticsPage
      key={orgId}
      orgId={orgId}
      range={search.range}
      projectId={search.projectId}
      onSearchChange={(next) => void navigate({ search: next })}
    />
  );
}

/** The flag request failed. Retry re-runs the route's beforeLoad. */
function AnalyticsError({ error }: { error: unknown }) {
  const router = useRouter();
  return <ErrorState error={failureFeedback(error)} onRetry={() => void router.invalidate()} />;
}
