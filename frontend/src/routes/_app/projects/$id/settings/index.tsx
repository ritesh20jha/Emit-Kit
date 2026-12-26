import { createFileRoute } from "@tanstack/react-router";
import { ProjectSettings } from "@/features/project-settings";

/** General: the webhook, the output mode and the delete action. */
export const Route = createFileRoute("/_app/projects/$id/settings/")({
  component: GeneralRoute,
});

function GeneralRoute() {
  const { id } = Route.useParams();
  return <ProjectSettings projectId={id} />;
}
