import type { components } from "@/lib/api/generated/schema";

/** A feature flag key, as the backend's FeatureFlag enum names it. */
export type FeatureFlag = components["schemas"]["FeatureFlag"];

/** "pending" while the flag list is loading, otherwise whether the flag is on. */
export type FeatureStatus = "pending" | "on" | "off";
