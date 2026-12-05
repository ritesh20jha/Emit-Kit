import { queryOptions } from "@tanstack/react-query";
import { toAppError } from "@/lib/api/appError";
import { api } from "@/lib/api/client";
import { qk } from "@/lib/api/queryKeys";
import type { Me } from "@/lib/auth/session";
import type { FeatureFlag } from "./flags";

/** The flags that are on for one org, from GET /me?orgId=. Route guards call this from beforeLoad. */
export const featuresQueryOptions = (orgId: string) =>
  queryOptions({
    queryKey: qk.features(orgId),
    // Matches the server's 30 s flag cache: refetching sooner would return the same list.
    staleTime: 30_000,
    queryFn: async (): Promise<FeatureFlag[]> => {
      const { data, error, response } = await api.GET("/me", { params: { query: { orgId } } });
      if (!response.ok) throw toAppError(response, error);
      return (data as Me).features;
    },
  });
