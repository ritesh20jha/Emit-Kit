import { createFileRoute } from "@tanstack/react-router";
import { SpecEditor } from "@/features/spec-editor";
import { SourceGate, selectedSourceSlug } from "@/features/spec-sources";

/** The project's spec editor: the spec with inline problems, save, save & generate and dry run. */
export const Route = createFileRoute("/_app/projects/$id/editor")({
  component: EditorRoute,
});

function EditorRoute() {
  const { id } = Route.useParams();
  const slug = selectedSourceSlug(Route.useSearch());
  return <SourceGate projectId={id} slug={slug}>{(source) => <SpecEditor projectId={id} source={source} />}</SourceGate>;
}
