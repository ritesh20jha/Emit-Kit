import type { components } from "@/lib/api/generated/schema";

type NotificationItem = components["schemas"]["NotificationItem"];
type NotificationPage = components["schemas"]["NotificationPage"];

/**
 * One frame of the live feed: the caller's unread count across every org, and the newest row (or null). Written out
 * here rather than taken from the generated FeedFrame, which also lists `size` and `status`. The feed never sends those.
 */
export interface FeedFrame {
  seq: number;
  unreadCount: number;
  latest: NotificationItem | null;
}

/** The unread count to show: the live frame's when one has arrived, else the first page's, else 0. */
export function unreadFrom(frame: FeedFrame | undefined, page: NotificationPage | undefined): number {
  return frame?.unreadCount ?? page?.unreadCount ?? 0;
}
