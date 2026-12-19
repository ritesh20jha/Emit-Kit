import { useQuery, type UseQueryOptions, type QueryClient } from "@tanstack/react-query";
import type { MultiTagClient } from "@acme/petstore-sdk";
import { storeKeys } from "../keys.js";

export function useListStoreOrdersQuery(
  client: MultiTagClient,
  args: Parameters<MultiTagClient["store"]["listStoreOrders"]>,
  options?: Omit<UseQueryOptions<Awaited<ReturnType<MultiTagClient["store"]["listStoreOrders"]>>>, "queryKey" | "queryFn">,
) {
  return useQuery({
    queryKey: storeKeys.listStoreOrders(args),
    queryFn: () => client.store.listStoreOrders(...args),
    ...options,
  });
}

export function invalidateStore(queryClient: QueryClient): Promise<void> {
  return queryClient.invalidateQueries({ queryKey: storeKeys.all });
}
