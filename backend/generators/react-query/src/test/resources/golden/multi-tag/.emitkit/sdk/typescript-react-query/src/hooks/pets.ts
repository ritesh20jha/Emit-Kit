import { useQuery, type UseQueryOptions, type QueryClient } from "@tanstack/react-query";
import type { MultiTagClient } from "@acme/petstore-sdk";
import { petsKeys } from "../keys.js";

export function useGetPetInventoryQuery(
  client: MultiTagClient,
  args: Parameters<MultiTagClient["pets"]["getPetInventory"]>,
  options?: Omit<UseQueryOptions<Awaited<ReturnType<MultiTagClient["pets"]["getPetInventory"]>>>, "queryKey" | "queryFn">,
) {
  return useQuery({
    queryKey: petsKeys.getPetInventory(args),
    queryFn: () => client.pets.getPetInventory(...args),
    ...options,
  });
}

export function invalidatePets(queryClient: QueryClient): Promise<void> {
  return queryClient.invalidateQueries({ queryKey: petsKeys.all });
}
