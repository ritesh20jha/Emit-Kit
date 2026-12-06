import type { ReactNode } from "react";
import { useFeature } from "@/lib/features";
import { PageHeader, type RouteTab, RouteTabs } from "@/ui";

export interface SettingsLayoutProps {
  orgId: string;
  children: ReactNode;
}

/**
 * The org Settings header and sub-nav, with the section below. Flagged tabs appear only while their flag is on for this
 * org; the tab strip shows only when there is more than one tab, so with every flag off the page is the v1 Settings page.
 */
export function SettingsLayout({ orgId, children }: SettingsLayoutProps) {
  const base = `/orgs/${orgId}/settings`;
  // Every flag is read on every render, in table order, so the hooks run the same way each time.
  const tokens = useFeature("API_TOKENS", orgId);
  const invites = useFeature("INVITES", orgId);
  const notifications = useFeature("NOTIFICATIONS", orgId);
  const credentials = useFeature("DIRECT_PUBLISH", orgId);

  const tabs: RouteTab[] = [
    { to: base, label: "General" },
    ...(tokens ? [{ to: `${base}/tokens`, label: "Tokens" }] : []),
    ...(invites ? [{ to: `${base}/invites`, label: "Invites" }] : []),
    ...(notifications ? [{ to: `${base}/notifications`, label: "Notifications" }] : []),
    ...(credentials ? [{ to: `${base}/credentials`, label: "Credentials" }] : []),
  ];

  return (
    <div className="flex flex-col gap-6">
      <PageHeader title="Settings" description="Organization details and how they are kept in step with GitHub." />
      {tabs.length > 1 && <RouteTabs tabs={tabs} label="Organization settings" />}
      {children}
    </div>
  );
}
