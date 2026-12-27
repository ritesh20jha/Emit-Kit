import { type ComponentType, lazy, Suspense } from "react";
import { useFeature } from "@/lib/features";

/**
 * Loaded on first render, so the bell's code stays out of the initial bundle. A chunk that fails to load renders
 * nothing: the top bar keeps its other controls.
 */
const NotificationBell = lazy<ComponentType>(() =>
  import("./NotificationBell")
    .then((module) => ({ default: module.NotificationBell }))
    .catch(() => ({ default: () => null })),
);

/** The bell in the top bar, shown only when IN_APP_FEED is on for the org. Off means no bell and no stream. */
export function NotificationBellSlot({ orgId }: { orgId: string | undefined }) {
  const enabled = useFeature("IN_APP_FEED", orgId);
  if (!enabled) return null;
  return (
    <Suspense fallback={null}>
      <NotificationBell />
    </Suspense>
  );
}
