import { z } from "zod";

/** The slug of the project's default source. It never appears in the URL. */
export const DEFAULT_SOURCE = "default";

const SLUG = /^[a-z0-9][a-z0-9-]{0,39}$/;

/**
 * The router reads each search value as JSON, so `?source=2024` arrives as a number. Numbers and booleans are read as
 * text first. An invalid value becomes undefined, which means the default source.
 */
export const sourceSearchSchema = z.object({
  source: z
    .preprocess(
      (value) => (typeof value === "number" || typeof value === "boolean" ? String(value) : value),
      z.string().regex(SLUG).optional(),
    )
    .catch(undefined),
});

/**
 * Reads the source from the URL for a route's `validateSearch`. The key is always there, so the router replaces an
 * invalid value.
 */
export function parseSourceSearch(search: Record<string, unknown>): { source?: string } {
  return { source: sourceSearchSchema.parse(search).source };
}

/** The slug the URL selects. Without one, it is the default source. */
export function selectedSourceSlug(search: { source?: string }): string {
  return search.source ?? DEFAULT_SOURCE;
}

/** A link to `to` that keeps the source. The default source leaves `source` out, so v1 URLs stay clean. */
export function withSource(to: string, slug: string): { to: string; search: Record<string, string> } {
  return { to, search: slug === DEFAULT_SOURCE ? {} : { source: slug } };
}

/**
 * Switches the URL to another source. Cursor, from and to name rows of the source being left, so they are dropped;
 * filters such as status stay.
 */
export function switchSource<T extends object>(
  prev: T,
  slug: string,
): T & { source?: string; cursor?: undefined; from?: undefined; to?: undefined } {
  return {
    ...prev,
    source: slug === DEFAULT_SOURCE ? undefined : slug,
    cursor: undefined,
    from: undefined,
    to: undefined,
  };
}
