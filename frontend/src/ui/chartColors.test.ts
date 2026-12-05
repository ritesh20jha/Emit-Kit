import { describe, expect, it } from "vitest";
import { runStatusColor, seriesColor, seriesColors } from "./chartColors";

describe("chartColors", () => {
  it("series colours are token references and wrap around", () => {
    expect(seriesColor(0)).toBe("var(--color-accent)");
    expect(seriesColor(seriesColors.length)).toBe(seriesColors[0]);
    expect(seriesColors.every((c) => c.startsWith("var(--color-"))).toBe(true);
  });
  it.each([
    ["SUCCESS", "var(--color-status-success)"],
    ["FAILED", "var(--color-status-failed)"],
    ["RUNNING", "var(--color-status-running)"],
    ["AWAITING_APPROVAL", "var(--color-status-awaiting)"],
    ["QUEUED", "var(--color-status-neutral)"],
    ["CANCELLED", "var(--color-status-neutral)"],
  ] as const)("%s maps to its status token", (status, token) => {
    expect(runStatusColor(status)).toBe(token);
  });
});
