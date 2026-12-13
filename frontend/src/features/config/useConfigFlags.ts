import type { FeatureFlag } from "@/lib/features";
import { useFeature } from "@/lib/features";

/** The flags that gate an output, a language or the generated-tests toggle. */
const CONFIG_FLAGS = [
  "OUTPUT_POSTMAN",
  "OUTPUT_MOCK",
  "OUTPUT_REACT_QUERY",
  "OUTPUT_DOCS_SITE",
  "SDK_GO",
  "SDK_CSHARP",
  "SDK_KOTLIN",
  "SDK_TESTS",
] as const satisfies readonly FeatureFlag[];

/** One boolean per element of a tuple, keeping its length. */
type FlagSlots<T extends readonly unknown[]> = { [K in keyof T]: boolean };

/**
 * The config flags that are on for one org. The hook calls are written out one per flag rather than looped,
 * because the rules of hooks reject a hook inside a loop or callback. They run in CONFIG_FLAGS order on every
 * render, so the hook order never changes. Add a call here when a flag is added to CONFIG_FLAGS.
 */
export function useConfigFlags(orgId: string): ReadonlySet<FeatureFlag> {
  // One slot per CONFIG_FLAGS entry: tsc fails when a flag and its call are not added or dropped together.
  const on: FlagSlots<typeof CONFIG_FLAGS> = [
    useFeature(CONFIG_FLAGS[0], orgId),
    useFeature(CONFIG_FLAGS[1], orgId),
    useFeature(CONFIG_FLAGS[2], orgId),
    useFeature(CONFIG_FLAGS[3], orgId),
    useFeature(CONFIG_FLAGS[4], orgId),
    useFeature(CONFIG_FLAGS[5], orgId),
    useFeature(CONFIG_FLAGS[6], orgId),
    useFeature(CONFIG_FLAGS[7], orgId),
  ];
  return new Set<FeatureFlag>(CONFIG_FLAGS.filter((_, index) => on[index]));
}
