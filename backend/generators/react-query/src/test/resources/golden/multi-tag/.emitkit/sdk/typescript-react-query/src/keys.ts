import type { MultiTagClient } from "@acme/petstore-sdk";

export const petsKeys = {
  all: ["pets"] as const,
  getPetInventory: (args: Parameters<MultiTagClient["pets"]["getPetInventory"]>) => ["pets", "getPetInventory", args] as const,
};

export const storeKeys = {
  all: ["store"] as const,
  listStoreOrders: (args: Parameters<MultiTagClient["store"]["listStoreOrders"]>) => ["store", "listStoreOrders", args] as const,
};

export const adminKeys = {
  all: ["admin"] as const,
  resetPets: (args: Parameters<MultiTagClient["admin"]["resetPets"]>) => ["admin", "resetPets", args] as const,
};
