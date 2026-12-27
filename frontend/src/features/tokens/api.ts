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
 * Revokes one token. The row goes at once. A failure puts that row back and no other, so a revoke that finished in the
 * meantime stays gone. The list is read again when the last revoke in flight settles. Until then, a token whose revoke
 * is pending is hidden by usePendingRevokeIds, even when a read brings it back.
 */
export function useRevokeToken(orgId: string) {
  const queryClient = useQueryClient();
  const key = qk.orgs.tokens(orgId);
  const mutationKey = qk.orgs.tokenRevokes(orgId);
  return useMutation({
    mutationKey,
    // As for create: a revoke made offline is sent, and its failure restores the row, rather than hanging paused.
    networkMode: "always",
    mutationFn: async (token: Token): Promise<void> => {
      const { error, response } = await api.DELETE("/tokens/{tid}", { params: { path: { tid: token.id } } });
      if (!response.ok) throw toAppError(response, error);
    },
    onMutate: async (token): Promise<{ index: number } | undefined> => {
      await queryClient.cancelQueries({ queryKey: key });
      const rows = queryClient.getQueryData<Token[]>(key);
      const index = rows?.findIndex((row) => row.id === token.id) ?? -1;
      // Nothing cached, or the row is not listed: there is nothing to remove, so the cache is not written.
      if (rows === undefined || index < 0) return undefined;
      queryClient.setQueryData<Token[]>(key, rows.filter((row) => row.id !== token.id));
      return { index };
    },
    onError: (error, token, removed) => {
      if (removed) {
        // Puts this token back into the list as it is now, at its old place as far as the list allows.
        queryClient.setQueryData<Token[]>(key, (rows) => {
          if (rows === undefined || rows.some((row) => row.id === token.id)) return rows;
          const at = Math.min(removed.index, rows.length);
          return [...rows.slice(0, at), token, ...rows.slice(at)];
        });
      }
      toast.error(failureFeedback(error));
    },
    // In the hook, not in mutate(): the toast must still show if the dialog or the page has gone. The row is dropped
    // from the cache here too, so a read made while this revoke was pending cannot show it once it has succeeded.
    onSuccess: (_data, token) => {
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

/** The ids of the tokens whose revoke is still in flight. The list hides them until each revoke settles. */
export function usePendingRevokeIds(orgId: string): string[] {
  return useMutationState({
    filters: { mutationKey: qk.orgs.tokenRevokes(orgId), status: "pending" },
    select: (mutation) => (mutation.state.variables as Token).id,
  });
}
