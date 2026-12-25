import { describe, expect, it } from "vitest";
import { formatDay, formatPercent, formatSeconds } from "./shared";

describe("chart formatters", () => {
  it.each([
    ["2026-11-27", "Nov 27"],
    ["2026-01-05", "Jan 5"],
    ["2026-12-31", "Dec 31"],
  ])("formatDay(%s) is %s, read from the string with no local time zone", (day, label) => {
    expect(formatDay(day)).toBe(label);
  });

  it("formatSeconds turns milliseconds into seconds with one decimal, and null into a dash", () => {
    expect(formatSeconds(40_000)).toBe("40.0 s");
    expect(formatSeconds(1_234)).toBe("1.2 s");
    expect(formatSeconds(null)).toBe("–");
  });

  it("formatPercent shows one decimal and null as a dash", () => {
    expect(formatPercent(66.666)).toBe("66.7%");
    expect(formatPercent(null)).toBe("–");
  });
});
