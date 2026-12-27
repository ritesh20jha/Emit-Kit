import { queryOptions, useMutation, useMutationState, useQueryClient } from "@tanstack/react-query";
import { failureFeedback, toAppError } from "@/lib/api/appError";
import { api } from "@/lib/api/client";
import type { components } from "@/lib/api/generated/schema";
import { qk } from "@/lib/api/queryKeys";
import { toast } from "@/ui";

export type Token = components["schemas"]["TokenResponse"];
export type CreateTokenRequest = components["schemas"]["CreateTokenRequest"];
export type CreateTokenResponse = components["schemas"]["CreateTokenResponse"];

/** The prefix as the list and the dialogs show it. The rest of a token is never shown. */
export function tokenPrefixLabel(prefix: string): string {
  return `ek_${prefix}_…`;
}

export function tokensQuery(orgId: string) {
  return queryOptions({
    queryKey: qk.orgs.tokens(orgId),
    queryFn: async (): Promise<Token[]> => {
      const { data, error, response } = await api.GET("/orgs/{orgId}/tokens", { params: { path: { orgId } } });
      if (!response.ok) throw toAppError(response, error);
      return data as Token[];
    },
  });
}

/**
 * Creates a token. The response is the only copy of the plaintext, so the mutation is dropped as soon as it is read
 * (gcTime 0, and the dialog resets it). The list is read again without the caller waiting for it.
 */
export function useCreateToken(orgId: string) {
  const queryClient = useQueryClient();
  return useMutation({
    mutationFn: async (body: CreateTokenRequest): Promise<CreateTokenResponse> => {
      const { data, error, response } = await api.POST("/orgs/{orgId}/tokens", { params: { path: { orgId } }, body });
      if (!response.ok) throw toAppError(response, error);
      return data as CreateTokenResponse;
    },
    gcTime: 0,
    // Runs even when the browser is offline, so a failed request is sent and reported, not left paused.
    networkMode: "always",
    onSuccess: () => {
      void queryClient.invalidateQueries({ queryKey: qk.orgs.tokens(orgId) });
    },
  });
}

/**
 * Revokes one token. The row is hidden at once by useHiddenRevokeIds, not taken out of the cache, so a failure shows it
 * again with nothing to restore. The list is read again when the last revoke in flight settles.
 */
export function useRevokeToken(orgId: string) {
  const queryClient = useQueryClient();
  const key = qk.orgs.tokens(orgId);
  const mutationKey = qk.orgs.tokenRevokes(orgId);
  return useMutation({
    mutationKey,
    // As for create: a revoke made offline is sent, and its failure shows the row again, rather than hanging paused.
    networkMode: "always",
    mutationFn: async (token: Token): Promise<void> => {
      const { error, response } = await api.DELETE("/tokens/{tid}", { params: { path: { tid: token.id } } });
      if (!response.ok) throw toAppError(response, error);
    },
    // The toasts are in the hook, not in mutate(): they must still show if the dialog or the page has gone.
    onError: (error) => {
      toast.error(failureFeedback(error));
    },
    onSuccess: (_data, token) => {
      // The row stays hidden only while the mutation is kept, so it also leaves the cache in case the next read fails.
      queryClient.setQueryData<Token[]>(key, (rows) => rows?.filter((row) => row.id !== token.id));
      toast.success("Token revoked");
    },
    onSettled: () => {
      // The mutation still counts as pending here, so a count of one means this is the last revoke in flight. The
      // refetch is not awaited, so a revoke that settles during it still sees the count it expects.
      if (queryClient.isMutating({ mutationKey }) === 1) void queryClient.invalidateQueries({ queryKey: key });
    },
  });
}

/**
 * The ids of the tokens to hide: every revoke that has not failed. A finished revoke counts too, because a list read
 * that started before it can still arrive afterwards with the token in it.
 */
export function useHiddenRevokeIds(orgId: string): string[] {
  return useMutationState({
    filters: {
      mutationKey: qk.orgs.tokenRevokes(orgId),
      predicate: (mutation) => mutation.state.status !== "error",
    },
    select: (mutation) => (mutation.state.variables as Token).id,
  });
}
