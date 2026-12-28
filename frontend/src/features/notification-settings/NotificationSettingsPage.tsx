import { type UseQueryResult, useQuery } from "@tanstack/react-query";
import { FileQuestion } from "lucide-react";
import { useRef, useState } from "react";
import { Panel } from "@/features/projects";
import { failureFeedback } from "@/lib/api/appError";
import { type FeatureFlag, featuresQueryOptions, useFeatureStatus } from "@/lib/features";
import { EmptyState, ErrorState } from "@/ui";
import { ChannelList, ChannelListSkeleton } from "./ChannelList";
import type { Channel } from "./api";

export interface NotificationSettingsPageProps {
  orgId: string;
}

type DialogState = { kind: "closed" } | { kind: "add" } | { kind: "edit"; channel: Channel };

/** Notification channels and rules for admins, behind the NOTIFICATIONS flag. Gates run in order: the flag, then the data. */
export function NotificationSettingsPage({ orgId }: NotificationSettingsPageProps) {
  const flag = useFeatureStatus("NOTIFICATIONS", orgId);
  // Read here rather than in a child, so a failed flag request is retried from this one query.
  const flags = useQuery(featuresQueryOptions(orgId));
  const headingRef = useRef<HTMLHeadingElement>(null);
  const [, setDialog] = useState<DialogState>({ kind: "closed" });

  if (flag === "pending") return <ChannelListSkeleton />;
  if (flag === "off") return <FlagOff flags={flags} />;
  return (
    <Panel title="Channels" headingRef={headingRef}>
      <ChannelList
        orgId={orgId}
        headingRef={headingRef}
        onAdd={() => setDialog({ kind: "add" })}
        onEdit={(channel) => setDialog({ kind: "edit", channel })}
      />
    </Panel>
  );
}

/** The flag is off, or its request failed with nothing cached. A failed request can be retried; a flag that is off cannot. */
function FlagOff({ flags }: { flags: UseQueryResult<FeatureFlag[], Error> }) {
  if (flags.isError && flags.data === undefined) {
    return <ErrorState error={failureFeedback(flags.error)} onRetry={() => void flags.refetch()} />;
  }
  return (
    <EmptyState
      icon={FileQuestion}
      title="Page not found"
      description="The address may be mistyped, or the page has moved."
    />
  );
}
