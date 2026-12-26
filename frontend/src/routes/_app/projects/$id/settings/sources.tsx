import { createFileRoute, notFound, useRouter } from "@tanstack/react-router";
import { projectQuery } from "@/features/projects";
import { SourcesPage } from "@/features/spec-sources/SourcesPage";
import { AppError, failureFeedback } from "@/lib/api/appError";
import { featuresQueryOptions } from "@/lib/features";
import { ErrorState, NoAccessState } from "@/ui";

/** The project's spec sources. The page is behind the MULTI_SPEC flag, which is read before the page renders. */
export const Route = createFileRoute("/_app/projects/$id/settings/sources")({
  beforeLoad: async ({ context, params }) => {
    const project = await context.queryClient.ensureQueryData(projectQuery(params.id));
    const features = await context.queryClient.ensureQueryData(featuresQueryOptions(project.orgId));
    if (!features.includes("MULTI_SPEC")) throw notFound();
    return { orgId: project.orgId };
  },
  errorComponent: SourcesError,
  component: SourcesRoute,
});

function SourcesRoute() {
  const { id } = Route.useParams();
  const { orgId } = Route.useRouteContext();
  return <SourcesPage projectId={id} orgId={orgId} />;
}

/** The flag or project request failed. Retry re-runs the route's beforeLoad. */
function SourcesError({ error }: { error: unknown }) {
  const router = useRouter();
  if (error instanceof AppError && error.status === 403) return <NoAccessState action="view this project" />;
  return <ErrorState error={failureFeedback(error)} onRetry={() => void router.invalidate()} />;
}
