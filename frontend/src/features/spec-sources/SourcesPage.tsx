import { useQuery } from "@tanstack/react-query";
import { Layers } from "lucide-react";
import { Panel, QueryBody } from "@/features/projects";
import { usePermission } from "@/lib/auth/permissions";
import { EmptyState } from "@/ui";
import { specSourcesQuery } from "./api";
import { SourceList } from "./SourceList";

export interface SourcesPageProps {
  projectId: string;
  orgId: string;
}

/** The project's spec sources. Anyone who can view the project sees the list; changing it needs CONFIG_EDIT. */
export function SourcesPage({ projectId, orgId }: SourcesPageProps) {
  const canEdit = usePermission("CONFIG_EDIT", orgId);
  const sources = useQuery(specSourcesQuery(projectId));
  return (
    <Panel title="Spec sources">
      {!canEdit && (
        <p className="text-sm text-fg-muted">You have view access. Ask an org admin to change the spec sources.</p>
      )}
      <QueryBody query={sources} label="the spec sources" noAccess="view this project">
        {(list) =>
          list.length === 0 ? (
            <EmptyState icon={Layers} title="No spec sources yet" description="Each source is an OpenAPI spec that this project generates from." />
          ) : (
            <SourceList sources={list} />
          )
        }
      </QueryBody>
    </Panel>
  );
}
