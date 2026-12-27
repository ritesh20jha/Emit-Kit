import { queryOptions, useMutation, useQueryClient } from "@tanstack/react-query";
import { useRef } from "react";
import { failureFeedback, toAppError } from "@/lib/api/appError";
import { api } from "@/lib/api/client";
import type { components } from "@/lib/api/generated/schema";
import { qk } from "@/lib/api/queryKeys";
import { toast } from "@/ui";

export type Token = components["schemas"]["TokenResponse"];
export type CreateTokenRequest = components["schemas"]["CreateTokenRequest"];
export type CreateTokenResponse = components["schemas"]["CreateTokenResponse"];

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
    onSuccess: () => {
      void queryClient.invalidateQueries({ queryKey: qk.orgs.tokens(orgId) });
    },
  });
}

/**
 * Revokes one token. The row goes at once. A failure puts back that row only, so a revoke that finished meanwhile stays
 * gone. The list is read again when the last revoke in flight settles, so a refetch cannot show a token whose revoke is
 * still pending.
 */
export function useRevokeToken(orgId: string) {
  const queryClient = useQueryClient();
  const key = qk.orgs.tokens(orgId);
  const inFlight = useRef(0);
  return useMutation({
    mutationFn: async (token: Token): Promise<void> => {
      const { error, response } = await api.DELETE("/tokens/{tid}", { params: { path: { tid: token.id } } });
      if (!response.ok) throw toAppError(response, error);
    },
    onMutate: async (token): Promise<{ index: number } | undefined> => {
      inFlight.current += 1;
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
    // In the hook, not in mutate(): the toast must still show if the dialog or the page has gone.
    onSuccess: () => {
      toast.success("Token revoked");
    },
    onSettled: async () => {
      inFlight.current -= 1;
      if (inFlight.current === 0) await queryClient.invalidateQueries({ queryKey: key });
    },
  });
}
