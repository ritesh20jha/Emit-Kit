// Keep zod out of this file: the route file loads it up front, and zod is outside the initial bundle budget.
/** The config page's URL search. `welcome=1` comes from the new-project wizard and shows the outputs prompt. */
export interface ConfigSearch {
  welcome?: 1;
}

/** Reads the search params. Anything else is dropped, so a stale link still opens the page. */
export function parseConfigSearch(search: Record<string, unknown>): ConfigSearch {
  const welcome: 1 | undefined = search.welcome === 1 || search.welcome === "1" ? 1 : undefined;
  return welcome === undefined ? {} : { welcome };
}
