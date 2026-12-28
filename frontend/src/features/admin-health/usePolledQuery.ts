import { type QueryKey, type UseQueryOptions, useQuery } from "@tanstack/react-query";
import { useState } from "react";

export interface PolledQuery<T> {
  data: T | undefined;
  /**
   * The error of the latest completed fetch, if it failed. With no data yet, it stays set while a retry is in flight.
   * Null once a fetch succeeds.
   */
  failure: Error | null;
  refetch: () => void;
}

/**
 * useQuery for a polled endpoint, with the last failure kept. A fetch that starts with no data clears the query's own
 * error and sets its status to pending, so every poll after a failed first load would flash the loading state. This
 * hook keeps the failure until data arrives.
 */
export function usePolledQuery<T, K extends QueryKey>(options: UseQueryOptions<T, Error, T, K>): PolledQuery<T> {
  const query = useQuery(options);
  // Held in state, not read from the query, because the query drops its error while a retry runs. Set during render
  // only when a new failure arrives, which React allows for state of the same component.
  const [lastFailure, setLastFailure] = useState<Error | null>(null);
  if (query.error !== null && query.error !== lastFailure) setLastFailure(query.error);
  if (query.data !== undefined && query.error === null && lastFailure !== null) setLastFailure(null);
  return {
    data: query.data,
    failure: query.error ?? (query.data === undefined ? lastFailure : null),
    refetch: () => void query.refetch(),
  };
}
