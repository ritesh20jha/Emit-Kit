import { queryOptions, useMutation, useQueryClient } from "@tanstack/react-query";
import { AppError, failureFeedback, toAppError } from "@/lib/api/appError";
import { api } from "@/lib/api/client";
import type { components } from "@/lib/api/generated/schema";
import { qk } from "@/lib/api/queryKeys";
import { toast } from "@/ui";

export type Channel = components["schemas"]["ChannelResponse"];
export type ChannelRequest = components["schemas"]["ChannelRequest"];
export type ChannelPatchRequest = components["schemas"]["ChannelPatchRequest"];
export type Rule = components["schemas"]["RuleDto"];
type ProjectDetail = components["schemas"]["ProjectDetail"];

/** A 403: the user may not manage this org's notifications. It wins over rows that are already cached. */
export function isForbidden(error: unknown): boolean {
  return error instanceof AppError && error.status === 403;
}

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
    // Awaited, so the caller sees the refreshed list: a channel deleted elsewhere leaves it, and focus can follow.
    onError: async (error) => {
      toast.error(failureFeedback(error));
      await queryClient.invalidateQueries({ queryKey: qk.notifications.channels(orgId) });
    },
    // The channel's rules go with it. A read that started before the delete could put them back, so it is cancelled
    // first. Returned, so the mutation settles only after both lists are read again.
    onSuccess: async (_, channel) => {
      await queryClient.cancelQueries({ queryKey: qk.notifications.rules(orgId) });
      queryClient.setQueryData<Rule[]>(qk.notifications.rules(orgId), (old) =>
        old?.filter((rule) => rule.channelId !== channel.id),
      );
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
      // A channel deleted elsewhere leaves the list instead of failing on every click.
      void queryClient.invalidateQueries({ queryKey: qk.notifications.channels(orgId) });
    },
    onSuccess: () => {
      toast.success("Test sent");
      void queryClient.invalidateQueries({ queryKey: qk.notifications.channels(orgId) });
    },
  });
}

/**
 * Creates a channel. The body holds a webhook URL, a secret. gcTime only applies once nothing observes the mutation,
 * and the dialog observes it until it is reset, so the dialog resets it on success and on failure. The list is read
 * again before the promise settles, so the dialog closes onto it.
 */
export function useCreateChannel(orgId: string) {
  const queryClient = useQueryClient();
  return useMutation({
    mutationFn: async (body: ChannelRequest): Promise<Channel> => {
      const { data, error, response } = await api.POST("/orgs/{orgId}/notification-channels", {
        params: { path: { orgId } },
        body,
      });
      if (!response.ok) throw toAppError(response, error);
      return data as Channel;
    },
    gcTime: 0,
    onError: (error) => {
      toast.error(failureFeedback(error));
    },
    onSuccess: async () => {
      await queryClient.invalidateQueries({ queryKey: qk.notifications.channels(orgId) });
    },
  });
}

/**
 * Changes a channel. The body holds only the fields that changed, and a webhook URL only when one was typed. Reset and
 * refreshed as create is.
 */
export function useUpdateChannel(orgId: string, cid: string) {
  const queryClient = useQueryClient();
  return useMutation({
    mutationFn: async (body: ChannelPatchRequest): Promise<Channel> => {
      const { data, error, response } = await api.PATCH("/orgs/{orgId}/notification-channels/{cid}", {
        params: { path: { orgId, cid } },
        body,
      });
      if (!response.ok) throw toAppError(response, error);
      return data as Channel;
    },
    gcTime: 0,
    onError: (error) => {
      toast.error(failureFeedback(error));
      // The dialog stays open on failure; the list is read again so a channel deleted elsewhere leaves it.
      void queryClient.invalidateQueries({ queryKey: qk.notifications.channels(orgId) });
    },
    onSuccess: async () => {
      await queryClient.invalidateQueries({ queryKey: qk.notifications.channels(orgId) });
    },
  });
}

/** The org's rules, every scope. The grid filters them; a save sends the whole list. */
export function rulesQuery(orgId: string) {
  return queryOptions({
    queryKey: qk.notifications.rules(orgId),
    queryFn: async (): Promise<Rule[]> => {
      const { data, error, response } = await api.GET("/orgs/{orgId}/notification-rules", {
        params: { path: { orgId } },
      });
      if (!response.ok) throw toAppError(response, error);
      return data as Rule[];
    },
  });
}

/** Replaces every rule of the org with the list sent. The response is the saved list, and it goes into the cache. */
export function useSaveRules(orgId: string) {
  const queryClient = useQueryClient();
  return useMutation({
    mutationFn: async (rules: Rule[]): Promise<Rule[]> => {
      const { data, error, response } = await api.PUT("/orgs/{orgId}/notification-rules", {
        params: { path: { orgId } },
        body: rules,
      });
      if (!response.ok) throw toAppError(response, error);
      return data as Rule[];
    },
    onError: (error) => {
      toast.error(failureFeedback(error));
      // Any of the three lists may be stale, so each is read again; the edits stay, so the user can retry. A project
      // another admin deleted leaves the options, and its rule leaves the rules.
      void queryClient.invalidateQueries({ queryKey: qk.notifications.channels(orgId) });
      void queryClient.invalidateQueries({ queryKey: qk.notifications.rules(orgId) });
      void queryClient.invalidateQueries({ queryKey: qk.projects.options(orgId) });
    },
    onSuccess: async (saved) => {
      // A read that started before the save would put back the list from before it, so it is cancelled first.
      await queryClient.cancelQueries({ queryKey: qk.notifications.rules(orgId) });
      queryClient.setQueryData(qk.notifications.rules(orgId), saved);
    },
  });
}

/**
 * Sets or clears the caller's email mute for one project. The switch moves at once, and only emailMuted changes in the
 * project's cache entry. A failure puts that one field back and toasts; the entry is read again once the request settles.
 */
export function useSetMute(projectId: string) {
  const queryClient = useQueryClient();
  const key = qk.projects.one(projectId);
  return useMutation({
    mutationFn: async (muted: boolean): Promise<void> => {
      if (muted) {
        const { error, response } = await api.PUT("/me/notification-mutes/{projectId}", {
          params: { path: { projectId } },
        });
        if (!response.ok) throw toAppError(response, error);
      } else {
        const { error, response } = await api.DELETE("/me/notification-mutes/{projectId}", {
          params: { path: { projectId } },
        });
        if (!response.ok) throw toAppError(response, error);
      }
    },
    onMutate: async (muted) => {
      // A read that started before the change would put the old value back, so it is cancelled first.
      await queryClient.cancelQueries({ queryKey: key });
      queryClient.setQueryData<ProjectDetail>(key, (old) => (old ? { ...old, emailMuted: muted } : old));
    },
    onError: (error, muted) => {
      // The value before this toggle was the opposite of what was asked for.
      queryClient.setQueryData<ProjectDetail>(key, (old) => (old ? { ...old, emailMuted: !muted } : old));
      toast.error(failureFeedback(error));
    },
    onSettled: () => {
      void queryClient.invalidateQueries({ queryKey: key });
    },
  });
}
