import { useQuery, type UseQueryOptions, useMutation, type UseMutationOptions, type QueryClient } from "@tanstack/react-query";
import type { PetstoreClient } from "@acme/petstore-sdk";
import { petsKeys } from "../keys.js";

export function useListPetsQuery(
  client: PetstoreClient,
  args: Parameters<PetstoreClient["pets"]["listPets"]>,
  options?: Omit<UseQueryOptions<Awaited<ReturnType<PetstoreClient["pets"]["listPets"]>>>, "queryKey" | "queryFn">,
) {
  return useQuery({
    queryKey: petsKeys.listPets(args),
    queryFn: () => client.pets.listPets(...args),
    ...options,
  });
}

export function useCreatePetMutation(
  client: PetstoreClient,
  options?: Omit<UseMutationOptions<Awaited<ReturnType<PetstoreClient["pets"]["createPet"]>>, unknown, Parameters<PetstoreClient["pets"]["createPet"]>>, "mutationFn">,
) {
  return useMutation({
    mutationFn: (args: Parameters<PetstoreClient["pets"]["createPet"]>) => client.pets.createPet(...args),
    ...options,
  });
}

export function useGetPetByIdQuery(
  client: PetstoreClient,
  args: Parameters<PetstoreClient["pets"]["getPetById"]>,
  options?: Omit<UseQueryOptions<Awaited<ReturnType<PetstoreClient["pets"]["getPetById"]>>>, "queryKey" | "queryFn">,
) {
  return useQuery({
    queryKey: petsKeys.getPetById(args),
    queryFn: () => client.pets.getPetById(...args),
    ...options,
  });
}

export function invalidatePets(queryClient: QueryClient): Promise<void> {
  return queryClient.invalidateQueries({ queryKey: petsKeys.all });
}
