import { cloneElement, createElement, isValidElement, type ReactNode } from "react";

/**
 * jsdom has no layout, so Recharts' ResponsiveContainer would wait for a size it never gets. This swaps it for a
 * fixed box and hands the chart that size. Use it from a test file with vi.mock("recharts", ...).
 */
export function withFixedSizeCharts<T extends object>(actual: T) {
  const size = { width: 600, height: 256 };
  return {
    ...actual,
    ResponsiveContainer: ({ children }: { children: ReactNode }) =>
      createElement("div", { style: size }, isValidElement(children) ? cloneElement(children, size as object) : children),
  };
}
