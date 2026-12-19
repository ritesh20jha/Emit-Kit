import { useMutation, type UseMutationOptions, type QueryClient } from "@tanstack/react-query";
import type { MultiTagClient } from "@acme/petstore-sdk";
import { adminKeys } from "../keys.js";

export function useResetPetsMutation(
  client: MultiTagClient,
  options?: Omit<UseMutationOptions<Awaited<ReturnType<MultiTagClient["admin"]["resetPets"]>>, unknown, Parameters<MultiTagClient["admin"]["resetPets"]>>, "mutationFn">,
) {
  return useMutation({
    mutationFn: (args: Parameters<MultiTagClient["admin"]["resetPets"]>) => client.admin.resetPets(...args),
    ...options,
  });
}

export function invalidateAdmin(queryClient: QueryClient): Promise<void> {
  return queryClient.invalidateQueries({ queryKey: adminKeys.all });
}
