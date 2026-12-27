import { queryOptions, useMutation, useQueryClient } from "@tanstack/react-query";
import { toAppError } from "@/lib/api/appError";
import { api } from "@/lib/api/client";
import type { components } from "@/lib/api/generated/schema";
import { qk } from "@/lib/api/queryKeys";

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
