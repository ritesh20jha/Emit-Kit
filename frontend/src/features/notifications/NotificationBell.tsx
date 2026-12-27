import { useQuery, useQueryClient } from "@tanstack/react-query";
import { Bell } from "lucide-react";
import { useEffect, useRef } from "react";
import { qk } from "@/lib/api/queryKeys";
import { useEventStream } from "@/lib/sse/useEventStream";
import { Badge, DropdownMenu, IconButton } from "@/ui";
import { notificationsQuery } from "./api";
import { type FeedFrame, unreadFrom } from "./feedFrame";
import { NotificationDropdown } from "./NotificationDropdown";

const STREAM_URL = "/api/v1/me/notifications/stream";

/** The top-bar bell: the live unread count from the feed stream, and the dropdown of recent rows. */
export function NotificationBell() {
  const queryClient = useQueryClient();
  const { items } = useEventStream<FeedFrame>(STREAM_URL, { eventName: "feed" });
  const frame = items.at(-1);
  const page = useQuery(notificationsQuery());
  const unread = unreadFrom(frame, page.data);

  // A new newest row means the list is out of date. A frame that keeps the same newest row (a mark-read) does not.
  const latestId = frame?.latest?.id;
  const seenLatestId = useRef<string | undefined>(undefined);
  useEffect(() => {
    if (latestId === undefined || latestId === seenLatestId.current) return;
    seenLatestId.current = latestId;
    void queryClient.invalidateQueries({ queryKey: qk.feed });
  }, [latestId, queryClient]);

  const label = unread > 0 ? `Notifications, ${unread} unread` : "Notifications";
  return (
    <>
      <DropdownMenu
        align="end"
        trigger={
          <IconButton label={label} variant="ghost" size="sm" className="relative">
            <Bell aria-hidden="true" className="size-4" />
            {unread > 0 && (
              <Badge
                aria-hidden="true"
                variant="accent"
                className="pointer-events-none absolute -top-1 -right-1 h-4 min-w-4 justify-center bg-surface px-1 ring-2 ring-bg"
              >
                {unread > 99 ? "99+" : unread}
              </Badge>
            )}
          </IconButton>
        }
      >
        <NotificationDropdown unreadCount={unread} />
      </DropdownMenu>
      {/* Outside the button, so the name is not read out with each change. The text is always the real count. */}
      <span aria-live="polite" className="sr-only">
        {`${unread} unread`}
      </span>
    </>
  );
}
