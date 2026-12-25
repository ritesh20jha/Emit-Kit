import { describe, expect, it } from "vitest";
import { seriesColor } from "@/ui";
import type { AnalyticsDay } from "./shared";
import { STEP_ORDER, stepColor, stepSeries } from "./steps";
import { tint } from "./shared";

const day = (stepP95Ms: Record<string, number>): AnalyticsDay => ({
  breakingCount: 0,
  day: "2026-12-01",
  p50Ms: null,
  p95Ms: null,
  runs: 1,
  statusCounts: {},
  stepP95Ms,
  successRate: null,
  versionsReleased: 0,
});

describe("step colours", () => {
  it("the first six positions use the series palette and the rest are tints of it", () => {
    expect(stepColor(0)).toBe(seriesColor(0));
    expect(stepColor(5)).toBe(seriesColor(5));
    expect(stepColor(6)).toBe(tint(seriesColor(0)));
    expect(stepColor(6)).not.toBe(stepColor(0));
  });

  it("a step keeps its colour when earlier steps are absent from the range", () => {
    const both = stepSeries([day({ LINT_SPEC: 1, RUN_GENERATORS: 2 })]);
    const onlyLater = stepSeries([day({ RUN_GENERATORS: 2 })]);
    const colourOf = (series: typeof both, step: string) => series.find((item) => item.step === step)?.color;
    expect(colourOf(onlyLater, "RUN_GENERATORS")).toBe(colourOf(both, "RUN_GENERATORS"));
    expect(colourOf(onlyLater, "RUN_GENERATORS")).toBe(stepColor(STEP_ORDER.indexOf("RUN_GENERATORS")));
  });

  it("unknown step keys go last, labelled with the raw key, each with the same distinct colour", () => {
    const series = stepSeries([day({ NEW_ONE: 1, LINT_SPEC: 2, NEW_TWO: 3 })]);
    expect(series.map((item) => item.label)).toEqual(["Lint spec", "NEW_ONE", "NEW_TWO"]);
    const [, unknownA, unknownB] = series;
    expect(unknownA?.color).toBe(unknownB?.color);
    for (const known of STEP_ORDER.map((_, index) => stepColor(index))) expect(unknownA?.color).not.toBe(known);
  });
});
