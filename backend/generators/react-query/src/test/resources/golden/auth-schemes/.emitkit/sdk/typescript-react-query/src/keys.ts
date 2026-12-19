import type { AuthSchemesClient } from "@acme/petstore-sdk";

export const default_Keys = {
  all: ["default"] as const,
  getWithHeaderKey: (args: Parameters<AuthSchemesClient["default_"]["getWithHeaderKey"]>) => ["default", "getWithHeaderKey", args] as const,
  getWithQueryKey: (args: Parameters<AuthSchemesClient["default_"]["getWithQueryKey"]>) => ["default", "getWithQueryKey", args] as const,
  getWithBasic: (args: Parameters<AuthSchemesClient["default_"]["getWithBasic"]>) => ["default", "getWithBasic", args] as const,
  getWithOAuth: (args: Parameters<AuthSchemesClient["default_"]["getWithOAuth"]>) => ["default", "getWithOAuth", args] as const,
  getPublic: (args: Parameters<AuthSchemesClient["default_"]["getPublic"]>) => ["default", "getPublic", args] as const,
  getInherited: (args: Parameters<AuthSchemesClient["default_"]["getInherited"]>) => ["default", "getInherited", args] as const,
};
