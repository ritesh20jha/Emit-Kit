import { useQuery } from "@tanstack/react-query";
import { ProjectMuteToggle } from "@/features/notification-settings";
import { projectQuery, QueryBody } from "@/features/projects";
import type { SpecSource } from "@/features/spec-sources";
import { useFeature } from "@/lib/features";
import { HealthCard } from "./HealthCard";
import { LastRunCard } from "./LastRunCard";
import { RecentRuns } from "./RecentRuns";
import { SpecCard } from "./SpecCard";
import { VersionCard } from "./VersionCard";

/** The project at a glance: last run, version, spec, health and recent activity. `source` is the selected spec source. */
export function ProjectOverview({ projectId, source }: { projectId: string; source?: SpecSource }) {
  const project = useQuery(projectQuery(projectId));
  return (
    <QueryBody query={project} label="the project" noAccess="view this project">
      {(detail) => (
        <div className="grid gap-4 md:grid-cols-2">
          <div className="md:col-span-2">
            <LastRunCard project={detail} source={source} />
          </div>
          <VersionCard project={detail} source={source} />
          <SpecCard project={detail} source={source} />
          <HealthCard project={detail} />
          <div className="md:col-span-2">
            <RecentRuns project={detail} source={source} />
          </div>
          <MuteEmail projectId={detail.id} orgId={detail.orgId} muted={detail.emailMuted} />
        </div>
      )}
    </QueryBody>
  );
}

/** The mute toggle, shown only while NOTIFICATIONS is on for the project's org. The flag hook runs here, inside the render prop. */
function MuteEmail({ projectId, orgId, muted }: { projectId: string; orgId: string; muted: boolean }) {
  const on = useFeature("NOTIFICATIONS", orgId);
  if (!on) return null;
  return (
    // Keyed by project, so a pending mute on one project cannot touch another's switch.
    <div className="md:col-span-2">
      <ProjectMuteToggle key={projectId} projectId={projectId} muted={muted} />
    </div>
  );
}
