import { useQuery } from "@tanstack/react-query";
import { useMe } from "@/lib/auth/session";
import type { FeatureFlag, FeatureStatus } from "./flags";
import { featuresQueryOptions } from "./queries";

/**
 * Whether `flag` is on. Without `orgId` it reads the global list from /me; with `orgId` it reads that org's list.
 * "pending" while loading, "off" when the request fails.
 */
export function useFeatureStatus(flag: FeatureFlag, orgId?: string): FeatureStatus {
  const global = useMe();
  const scoped = useQuery({ ...featuresQueryOptions(orgId ?? ""), enabled: orgId !== undefined });
  const q = orgId === undefined ? global : scoped;
  if (q.isPending) return "pending";
  if (q.isError) return "off";
  const list = orgId === undefined ? global.data?.features : scoped.data;
  return list?.includes(flag) ? "on" : "off";
}

/** True only when the flag is on. False while loading, so use useFeatureStatus for page gates. */
export function useFeature(flag: FeatureFlag, orgId?: string): boolean {
  return useFeatureStatus(flag, orgId) === "on";
}
