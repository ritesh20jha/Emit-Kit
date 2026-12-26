import { useQuery, useQueryClient } from "@tanstack/react-query";
import { Layers } from "lucide-react";
import { useRef, useState } from "react";
import { Panel, QueryBody } from "@/features/projects";
import { usePermission } from "@/lib/auth/permissions";
import { useFeature } from "@/lib/features";
import { Button, EmptyState } from "@/ui";
import { type SpecSource, specSourcesQuery } from "./api";
import { RemoveSourceDialog } from "./RemoveSourceDialog";
import { SourceDialog } from "./SourceDialog";
import { SourceList } from "./SourceList";

export interface SourcesPageProps {
  projectId: string;
  orgId: string;
}

/** The dialog is closed, adding a source, or editing one. */
type DialogState = { mode: "add" } | { mode: "edit"; source: SpecSource };

/**
 * The project's spec sources. Anyone who can view the project sees the list; changing it needs CONFIG_EDIT. A URL
 * source has no Edit without SPEC_URL, because the server answers 404 for it.
 */
export function SourcesPage({ projectId, orgId }: SourcesPageProps) {
  const canEdit = usePermission("CONFIG_EDIT", orgId);
  const urlEnabled = useFeature("SPEC_URL", orgId);
  const queryClient = useQueryClient();
  const sources = useQuery(specSourcesQuery(projectId));
  const [dialog, setDialog] = useState<DialogState | null>(null);
  /** The source whose removal is being confirmed, or null. */
  const [removing, setRemoving] = useState<SpecSource | null>(null);
  const addButton = useRef<HTMLButtonElement>(null);
  const returnFocus = useRef<HTMLElement | null>(null);

  function openDialog(next: DialogState, opener: HTMLElement) {
    returnFocus.current = opener;
    setDialog(next);
  }

  function openRemove(source: SpecSource, opener: HTMLElement) {
    returnFocus.current = opener;
    setRemoving(source);
  }

  /**
   * Picks where focus goes when a dialog closes: the opener, or Add when the opener's source is no longer listed (a
   * removed source, or an edit that dropped it). The list is read from the cache, because the rows may not have
   * re-rendered yet when the dialog closes after a save.
   */
  function focusAfterClose(sourceId: string | undefined) {
    const listed = queryClient.getQueryData<SpecSource[]>(specSourcesQuery(projectId).queryKey) ?? [];
    const opened = sourceId === undefined || listed.some((source) => source.id === sourceId);
    if (!opened || !returnFocus.current?.isConnected) returnFocus.current = addButton.current;
  }

  function changeDialog(open: boolean) {
    if (open) return;
    focusAfterClose(dialog?.mode === "edit" ? dialog.source.id : undefined);
    setDialog(null);
  }

  function changeRemove(open: boolean) {
    if (open) return;
    focusAfterClose(removing?.id);
    setRemoving(null);
  }

  return (
    <Panel title="Spec sources">
      {canEdit ? (
        <div className="flex justify-end">
          <Button ref={addButton} onClick={(event) => openDialog({ mode: "add" }, event.currentTarget)}>
            Add source
          </Button>
        </div>
      ) : (
        <p className="text-sm text-fg-muted">You have view access. Ask an org admin to change the spec sources.</p>
      )}
      <QueryBody query={sources} label="the spec sources" noAccess="view this project">
        {(list) =>
          list.length === 0 ? (
            <EmptyState icon={Layers} title="No spec sources yet" description="Each source is an OpenAPI spec that this project generates from." />
          ) : (
            <SourceList
              sources={list}
              onEdit={canEdit ? (source, opener) => openDialog({ mode: "edit", source }, opener) : undefined}
              isEditable={(source) => urlEnabled || source.kind !== "URL"}
              onRemove={canEdit ? openRemove : undefined}
            />
          )
        }
      </QueryBody>
      {canEdit && (
        <SourceDialog
          open={dialog !== null}
          onOpenChange={changeDialog}
          projectId={projectId}
          source={dialog?.mode === "edit" ? dialog.source : undefined}
          urlEnabled={urlEnabled}
          returnFocusRef={returnFocus}
        />
      )}
      {canEdit && removing && (
        <RemoveSourceDialog
          source={removing}
          projectId={projectId}
          onOpenChange={changeRemove}
          returnFocusRef={returnFocus}
        />
      )}
    </Panel>
  );
}
