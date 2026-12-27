import { queryOptions, useMutation, useQueryClient } from "@tanstack/react-query";
import { useRouter } from "@tanstack/react-router";
import { failureFeedback, toAppError } from "@/lib/api/appError";
import { api } from "@/lib/api/client";
import type { components } from "@/lib/api/generated/schema";
import { qk } from "@/lib/api/queryKeys";
import { toast } from "@/ui";

export type Invite = components["schemas"]["InviteResponse"];
export type CreateInviteRequest = components["schemas"]["CreateInviteRequest"];
export type AcceptResult = components["schemas"]["AcceptInviteResponse"];

/** The pending invites of one org. The server lists only pending invites, with `expired` set by its own clock. */
export function invitesQuery(orgId: string) {
  return queryOptions({
    queryKey: qk.orgs.invites(orgId),
    queryFn: async (): Promise<Invite[]> => {
      const { data, error, response } = await api.GET("/orgs/{orgId}/invites", { params: { path: { orgId } } });
      if (!response.ok) throw toAppError(response, error);
      return data as Invite[];
    },
  });
}

/** Invites someone by email. The list is read again on settle, so the new invite shows up (or a failure leaves it as it was). */
export function useCreateInvite(orgId: string) {
  const queryClient = useQueryClient();
  return useMutation({
    mutationFn: async (body: CreateInviteRequest): Promise<Invite> => {
      const { data, error, response } = await api.POST("/orgs/{orgId}/invites", {
        params: { path: { orgId } },
        body,
      });
      if (!response.ok) throw toAppError(response, error);
      return data as Invite;
    },
    onSettled: () => queryClient.invalidateQueries({ queryKey: qk.orgs.invites(orgId) }),
  });
}

/**
 * Sends a pending invite again, renewing it if it has expired. Each row makes its own instance, so one row's busy state
 * and outcome never follow another row's. The toasts are in the options, so they show even if the row has gone.
 */
export function useResendInvite(orgId: string) {
  const queryClient = useQueryClient();
  return useMutation({
    mutationFn: async ({ id }: { id: string; email: string }): Promise<Invite> => {
      const { data, error, response } = await api.POST("/invites/{iid}/resend", { params: { path: { iid: id } } });
      if (!response.ok) throw toAppError(response, error);
      return data as Invite;
    },
    onSuccess: (_invite, { email }) => toast.success(`Invite resent to ${email}`),
    onError: (error) => toast.error(failureFeedback(error)),
    onSettled: () => queryClient.invalidateQueries({ queryKey: qk.orgs.invites(orgId) }),
  });
}

/** Cancels a pending invite. The variables are the invite id. */
export function useCancelInvite(orgId: string) {
  const queryClient = useQueryClient();
  return useMutation({
    mutationFn: async (iid: string): Promise<void> => {
      const { error, response } = await api.DELETE("/invites/{iid}", { params: { path: { iid } } });
      if (!response.ok) throw toAppError(response, error);
    },
    onSettled: () => queryClient.invalidateQueries({ queryKey: qk.orgs.invites(orgId) }),
  });
}

/**
 * Accepts the invite behind a link. Once the membership is saved, /me is read again so the new org is in the switcher
 * with its permissions, then the page goes to the org. invalidateQueries does not throw when that read fails, so a
 * failed /me still reaches the org.
 */
export function useAcceptInvite(token: string) {
  const queryClient = useQueryClient();
  const router = useRouter();
  return useMutation({
    mutationFn: async (): Promise<AcceptResult> => {
      const { data, error, response } = await api.POST("/invites/{token}/accept", { params: { path: { token } } });
      if (!response.ok) throw toAppError(response, error);
      return data as AcceptResult;
    },
    onSuccess: async ({ orgId }) => {
      await queryClient.invalidateQueries({ queryKey: qk.me, exact: true });
      // replace: the invite link is spent, so Back must not return to it.
      await router.navigate({ to: "/orgs/$orgId", params: { orgId }, replace: true });
    },
  });
}
