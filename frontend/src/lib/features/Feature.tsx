import type { ReactNode } from "react";
import type { FeatureFlag } from "./flags";
import { useFeature } from "./useFeature";

/** Renders `children` when `flag` is on, and `fallback` when it is off or still loading. */
export function Feature({
  flag,
  orgId,
  fallback = null,
  children,
}: {
  flag: FeatureFlag;
  orgId?: string;
  fallback?: ReactNode;
  children: ReactNode;
}): ReactNode {
  return useFeature(flag, orgId) ? children : fallback;
}
