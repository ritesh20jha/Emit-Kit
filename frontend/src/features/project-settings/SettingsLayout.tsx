import { useQuery } from "@tanstack/react-query";
import type { ReactNode } from "react";
import { projectQuery } from "@/features/projects";
import { withSource } from "@/features/spec-sources";
import { featuresQueryOptions } from "@/lib/features";
import { RouteTabs } from "@/ui";
import { settingsTabs } from "./settingsTabs";

export interface SettingsLayoutProps {
  projectId: string;
  /** The selected source's slug, which the sub-tabs keep. */
  source: string;
  children: ReactNode;
}

/**
 * The project settings sub-tabs, with the section below. The strip shows only when more than one tab is visible, so
 * with every flag off the page is the v1 settings page. The section always renders, even while the flags load.
 */
export function SettingsLayout({ projectId, source, children }: SettingsLayoutProps) {
  const project = useQuery(projectQuery(projectId));
  const orgId = project.data?.orgId;
  const features = useQuery({ ...featuresQueryOptions(orgId ?? ""), enabled: orgId !== undefined });
  const tabs = settingsTabs(projectId, new Set(features.data ?? [])).map((tab) => ({
    label: tab.label,
    ...withSource(tab.to, source),
  }));

  return (
    <div className="flex flex-col gap-6">
      {tabs.length > 1 && <RouteTabs tabs={tabs} label="Project settings" />}
      {children}
    </div>
  );
}
