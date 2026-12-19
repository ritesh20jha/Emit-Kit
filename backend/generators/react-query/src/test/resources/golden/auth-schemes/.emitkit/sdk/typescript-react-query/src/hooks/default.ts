import { useQuery, type UseQueryOptions, type QueryClient } from "@tanstack/react-query";
import type { AuthSchemesClient } from "@acme/petstore-sdk";
import { default_Keys } from "../keys.js";

export function useGetWithHeaderKeyQuery(
  client: AuthSchemesClient,
  args: Parameters<AuthSchemesClient["default_"]["getWithHeaderKey"]>,
  options?: Omit<UseQueryOptions<Awaited<ReturnType<AuthSchemesClient["default_"]["getWithHeaderKey"]>>>, "queryKey" | "queryFn">,
) {
  return useQuery({
    queryKey: default_Keys.getWithHeaderKey(args),
    queryFn: () => client.default_.getWithHeaderKey(...args),
    ...options,
  });
}

export function useGetWithQueryKeyQuery(
  client: AuthSchemesClient,
  args: Parameters<AuthSchemesClient["default_"]["getWithQueryKey"]>,
  options?: Omit<UseQueryOptions<Awaited<ReturnType<AuthSchemesClient["default_"]["getWithQueryKey"]>>>, "queryKey" | "queryFn">,
) {
  return useQuery({
    queryKey: default_Keys.getWithQueryKey(args),
    queryFn: () => client.default_.getWithQueryKey(...args),
    ...options,
  });
}

export function useGetWithBasicQuery(
  client: AuthSchemesClient,
  args: Parameters<AuthSchemesClient["default_"]["getWithBasic"]>,
  options?: Omit<UseQueryOptions<Awaited<ReturnType<AuthSchemesClient["default_"]["getWithBasic"]>>>, "queryKey" | "queryFn">,
) {
  return useQuery({
    queryKey: default_Keys.getWithBasic(args),
    queryFn: () => client.default_.getWithBasic(...args),
    ...options,
  });
}

export function useGetWithOAuthQuery(
  client: AuthSchemesClient,
  args: Parameters<AuthSchemesClient["default_"]["getWithOAuth"]>,
  options?: Omit<UseQueryOptions<Awaited<ReturnType<AuthSchemesClient["default_"]["getWithOAuth"]>>>, "queryKey" | "queryFn">,
) {
  return useQuery({
    queryKey: default_Keys.getWithOAuth(args),
    queryFn: () => client.default_.getWithOAuth(...args),
    ...options,
  });
}

export function useGetPublicQuery(
  client: AuthSchemesClient,
  args: Parameters<AuthSchemesClient["default_"]["getPublic"]>,
  options?: Omit<UseQueryOptions<Awaited<ReturnType<AuthSchemesClient["default_"]["getPublic"]>>>, "queryKey" | "queryFn">,
) {
  return useQuery({
    queryKey: default_Keys.getPublic(args),
    queryFn: () => client.default_.getPublic(...args),
    ...options,
  });
}

export function useGetInheritedQuery(
  client: AuthSchemesClient,
  args: Parameters<AuthSchemesClient["default_"]["getInherited"]>,
  options?: Omit<UseQueryOptions<Awaited<ReturnType<AuthSchemesClient["default_"]["getInherited"]>>>, "queryKey" | "queryFn">,
) {
  return useQuery({
    queryKey: default_Keys.getInherited(args),
    queryFn: () => client.default_.getInherited(...args),
    ...options,
  });
}

export function invalidateDefault_(queryClient: QueryClient): Promise<void> {
  return queryClient.invalidateQueries({ queryKey: default_Keys.all });
}
