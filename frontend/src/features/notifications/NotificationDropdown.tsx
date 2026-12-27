import { useQuery } from "@tanstack/react-query";
import { useNavigate } from "@tanstack/react-router";
import { Bell } from "lucide-react";
import { failureFeedback } from "@/lib/api/appError";
import type { components } from "@/lib/api/generated/schema";
import { relativeTime } from "@/lib/utils/dates";
import { cn } from "@/lib/utils/cn";
import { DropdownMenuItem, DropdownMenuSeparator, EmptyState, ErrorState, Skeleton } from "@/ui";
import { notificationsQuery, useMarkRead } from "./api";

type NotificationItem = components["schemas"]["NotificationItem"];

export interface NotificationDropdownProps {
  /** The unread count the bell shows. Decides whether "Mark all read" is available. */
  unreadCount: number;
}

/**
 * The bell's menu: the newest rows, then "Mark all read". Every control is a menu item, because the menu traps Tab
 * and only menu items take keyboard focus. Items and actions that keep the menu open call preventDefault.
 */
export function NotificationDropdown({ unreadCount }: NotificationDropdownProps) {
  const feed = useQuery(notificationsQuery());
  const markRead = useMarkRead();
  const navigate = useNavigate();

  // Selecting a row closes the menu, which unmounts this component. mutateAsync still runs to the end, so the row
  // navigates after the POST, on success or failure. The hook has already toasted a failure.
  async function openItem(item: NotificationItem) {
    try {
      await markRead.mutateAsync({ ids: [item.id] });
    } catch {
      // Shown by the hook's error toast. The user chose this row, so it still opens.
    }
    // The link is an app path from the server, not user input.
    void navigate({ to: item.link as "/" });
  }

  const failed = feed.data === undefined && feed.isError;
  const items = feed.data?.items ?? [];

  return (
    <div className="flex w-[min(24rem,calc(100vw-2rem))] flex-col">
      <div className="max-h-[min(28rem,70vh)] overflow-y-auto">
        {failed && (
          <>
            <ErrorState error={failureFeedback(feed.error)} />
            <DropdownMenuItem
              onSelect={(event) => {
                event.preventDefault();
                void feed.refetch();
              }}
            >
              Retry
            </DropdownMenuItem>
          </>
        )}
        {!failed && feed.data === undefined && (
          <div role="status" aria-busy="true" className="flex flex-col gap-2 p-2">
            <span className="sr-only">Loading notifications</span>
            <Skeleton className="h-12" />
            <Skeleton className="h-12" />
            <Skeleton className="h-12" />
          </div>
        )}
        {feed.data !== undefined && items.length === 0 && (
          <EmptyState icon={Bell} title="No notifications yet" />
        )}
        {items.map((item) => (
          <DropdownMenuItem
            key={item.id}
            onSelect={() => void openItem(item)}
            className="h-auto flex-col items-stretch gap-0.5 px-3 py-2"
          >
            <span className="flex min-w-0 items-start gap-2">
              <span className="min-w-0 flex-1">
                <span className={cn("line-clamp-2 block text-sm wrap-anywhere", item.readAt === null && "font-medium")}>
                  {item.title}
                </span>
                {item.body && (
                  <span className="line-clamp-2 block text-xs wrap-anywhere text-fg-muted">{item.body}</span>
                )}
                <span className="block text-xs text-fg-subtle">{relativeTime(item.createdAt)}</span>
              </span>
              {item.readAt === null && (
                <>
                  <span aria-hidden="true" className="mt-1.5 size-2 shrink-0 rounded-full bg-accent" />
                  <span className="sr-only">Unread</span>
                </>
              )}
            </span>
          </DropdownMenuItem>
        ))}
      </div>
      <DropdownMenuSeparator />
      <DropdownMenuItem
        disabled={unreadCount === 0}
        onSelect={(event) => {
          event.preventDefault();
          markRead.mutate({ all: true });
        }}
      >
        Mark all read
      </DropdownMenuItem>
    </div>
  );
}
