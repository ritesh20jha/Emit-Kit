import type { RunStatus } from "./StatusPill";

const SERIES_COLORS = [
  "var(--color-accent)",
  "var(--color-status-running)",
  "var(--color-status-awaiting)",
  "var(--color-status-success)",
  "var(--color-status-failed)",
  "var(--color-status-neutral)",
] as const;

/** Series colours for multi-series charts, in order. Each is a CSS var reference, so light and dark follow the tokens. */
export const seriesColors: readonly string[] = SERIES_COLORS;

/** Series colour for a zero-based index. Wraps around seriesColors. */
export function seriesColor(index: number): string {
  return SERIES_COLORS[index % SERIES_COLORS.length] ?? SERIES_COLORS[0];
}

/** Status colour for a run status. Matches the StatusPill tones. */
export function runStatusColor(status: RunStatus): string {
  switch (status) {
    case "SUCCESS":
      return "var(--color-status-success)";
    case "FAILED":
      return "var(--color-status-failed)";
    case "RUNNING":
      return "var(--color-status-running)";
    case "AWAITING_APPROVAL":
      return "var(--color-status-awaiting)";
    case "QUEUED":
    case "CANCELLED":
      return "var(--color-status-neutral)";
  }
}
