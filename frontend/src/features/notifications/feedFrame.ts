import type { components } from "@/lib/api/generated/schema";

type NotificationPage = components["schemas"]["NotificationPage"];

/** One frame of the live feed: the caller's unread count across every org, and the newest row (or null). */
export type FeedFrame = components["schemas"]["FeedFrame"];

/** The unread count to show: the live frame's when one has arrived, else the first page's, else 0. */
export function unreadFrom(frame: FeedFrame | undefined, page: NotificationPage | undefined): number {
  return frame?.unreadCount ?? page?.unreadCount ?? 0;
}
