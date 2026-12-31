import { useId } from "react";
import { Switch } from "@/ui";
import { useSetMute } from "./api";

export interface ProjectMuteToggleProps {
  projectId: string;
  /** The caller's current mute for this project. */
  muted: boolean;
}

/**
 * Mutes the signed-in user's email for one project. The overview imports it through the barrel, which exports only this
 * file, so nothing here may pull in the page's schemas or zod. A toggle sent while one is in flight is ignored; the
 * switch stays focusable, because a disabled control would drop focus.
 */
export function ProjectMuteToggle({ projectId, muted }: ProjectMuteToggleProps) {
  const labelId = useId();
  const helpId = useId();
  const mute = useSetMute(projectId);
  return (
    <div className="flex flex-wrap items-center justify-between gap-3 rounded-card border border-border bg-surface p-4 shadow-raised">
      <div className="min-w-0">
        <p id={labelId} className="text-sm font-medium text-fg">
          Mute email for this project
        </p>
        <p id={helpId} className="text-xs text-fg-muted">
          Stops this project&apos;s alerts to your public GitHub email address. Any other address of yours in a channel
          still gets them.
        </p>
      </div>
      <Switch
        aria-labelledby={labelId}
        aria-describedby={helpId}
        aria-disabled={mute.isPending || undefined}
        checked={muted}
        onCheckedChange={(next) => {
          if (!mute.isPending) mute.mutate(next);
        }}
      />
    </div>
  );
}
