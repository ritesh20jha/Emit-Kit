import { queryOptions, useMutation, useQueryClient } from "@tanstack/react-query";
import { failureFeedback, toAppError } from "@/lib/api/appError";
import { api } from "@/lib/api/client";
import type { components } from "@/lib/api/generated/schema";
import { qk } from "@/lib/api/queryKeys";
import { toast } from "@/ui";

export type Channel = components["schemas"]["ChannelResponse"];

export function channelsQuery(orgId: string) {
  return queryOptions({
    queryKey: qk.notifications.channels(orgId),
    queryFn: async (): Promise<Channel[]> => {
      const { data, error, response } = await api.GET("/orgs/{orgId}/notification-channels", {
        params: { path: { orgId } },
      });
      if (!response.ok) throw toAppError(response, error);
      return data as Channel[];
    },
  });
}

/** Deletes a channel. Its rules go with it on the server, so both lists are read again. */
export function useDeleteChannel(orgId: string) {
  const queryClient = useQueryClient();
  return useMutation({
    mutationFn: async (channel: Channel): Promise<void> => {
      const { error, response } = await api.DELETE("/orgs/{orgId}/notification-channels/{cid}", {
        params: { path: { orgId, cid: channel.id } },
      });
      if (!response.ok) throw toAppError(response, error);
    },
    onError: (error) => {
      toast.error(failureFeedback(error));
    },
    // Returned, so the mutation settles only after both lists are read again.
    onSuccess: async () => {
      await Promise.all([
        queryClient.invalidateQueries({ queryKey: qk.notifications.channels(orgId) }),
        queryClient.invalidateQueries({ queryKey: qk.notifications.rules(orgId) }),
      ]);
    },
  });
}

/** Queues a test notification. "Test sent" means queued, not delivered. */
export function useTestChannel(orgId: string) {
  const queryClient = useQueryClient();
  return useMutation({
    mutationFn: async (channel: Channel): Promise<void> => {
      const { error, response } = await api.POST("/orgs/{orgId}/notification-channels/{cid}/test", {
        params: { path: { orgId, cid: channel.id } },
      });
      if (!response.ok) throw toAppError(response, error);
    },
    onError: (error) => {
      toast.error(failureFeedback(error));
    },
    onSuccess: () => {
      toast.success("Test sent");
      void queryClient.invalidateQueries({ queryKey: qk.notifications.channels(orgId) });
    },
  });
}
