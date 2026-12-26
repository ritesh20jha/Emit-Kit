import type { FeatureFlag } from "@/lib/features";
import type { RouteTab } from "@/ui";

/** One sub-tab of the project settings. A row with a flag shows only while that flag is on for the org. */
export interface SettingsTab {
  path: "" | "/sources" | "/publishing";
  label: string;
  flag: FeatureFlag | null;
}

export const SETTINGS_TABS: SettingsTab[] = [
  { path: "", label: "General", flag: null },
  { path: "/sources", label: "Spec sources", flag: "MULTI_SPEC" },
];

/** The sub-tabs that show for a project. `enabled` holds the flags that are on for its org. */
export function settingsTabs(
  projectId: string,
  enabled: ReadonlySet<FeatureFlag>,
  rows: readonly SettingsTab[] = SETTINGS_TABS,
): RouteTab[] {
  return rows
    .filter((row) => row.flag === null || enabled.has(row.flag))
    .map((row) => ({ to: `/projects/${projectId}/settings${row.path}`, label: row.label }));
}
