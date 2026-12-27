import { queryOptions } from "@tanstack/react-query";
import { toAppError } from "@/lib/api/appError";
import { api } from "@/lib/api/client";
import type { components } from "@/lib/api/generated/schema";
import { qk } from "@/lib/api/queryKeys";

export type Token = components["schemas"]["TokenResponse"];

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
