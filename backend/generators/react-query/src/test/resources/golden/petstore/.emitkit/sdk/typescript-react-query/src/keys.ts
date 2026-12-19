import type { PetstoreClient } from "@acme/petstore-sdk";

export const petsKeys = {
  all: ["pets"] as const,
  listPets: (args: Parameters<PetstoreClient["pets"]["listPets"]>) => ["pets", "listPets", args] as const,
  createPet: (args: Parameters<PetstoreClient["pets"]["createPet"]>) => ["pets", "createPet", args] as const,
  getPetById: (args: Parameters<PetstoreClient["pets"]["getPetById"]>) => ["pets", "getPetById", args] as const,
};
