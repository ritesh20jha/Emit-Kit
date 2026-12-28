import { queryOptions, useMutation, useQueryClient } from "@tanstack/react-query";
import { failureFeedback, toAppError } from "@/lib/api/appError";
import { api } from "@/lib/api/client";
import type { components } from "@/lib/api/generated/schema";
import { qk } from "@/lib/api/queryKeys";
import { toast } from "@/ui";

export type NotificationPage = components["schemas"]["NotificationPage"];
export type MarkReadResponse = components["schemas"]["MarkReadResponse"];

/** Which rows to mark read: the listed ids, or every row in the feed. */
export type MarkReadVariables = { ids: string[] } | { all: true };

/** The first page of the caller's feed, newest first across every org. Its key is qk.feed, so a sign-out clears it. */
export function notificationsQuery() {
  return queryOptions({
    queryKey: qk.feed,
    queryFn: async (): Promise<NotificationPage> => {
      const { data, error, response } = await api.GET("/me/notifications", {
        params: { query: { limit: 10 } },
      });
      if (!response.ok) throw toAppError(response, error);
      return data as NotificationPage;
    },
  });
}

/**
 * Marks rows read, by id or all at once, and resolves with the unread count after. The feed is read again on settle,
 * success or not. The error toast is in the options, so it still shows if the calling component has unmounted.
 * networkMode "always" sends the request even while the browser reports offline, so a click fails with a toast
 * instead of waiting for the connection to come back.
 */
export function useMarkRead() {
  const queryClient = useQueryClient();
  return useMutation({
    mutationFn: async (variables: MarkReadVariables): Promise<MarkReadResponse> => {
      const { data, error, response } = await api.POST("/me/notifications/read", { body: variables });
      if (!response.ok) throw toAppError(response, error);
      return data as MarkReadResponse;
    },
    networkMode: "always",
    onError: (error) => toast.error(failureFeedback(error)),
    // Not returned: query-core awaits a returned promise before mutateAsync settles, and the caller navigates after
    // that. The refetch runs in the background, so the caller does not wait for it or its retries.
    onSettled: () => {
      void queryClient.invalidateQueries({ queryKey: qk.feed });
    },
  });
}
