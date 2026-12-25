import { describe, expect, it } from "vitest";
import { parseRange, rangeDates, validateSearch } from "./range";

describe("rangeDates", () => {
  it("30 days ending today UTC, inclusive", () => {
    expect(rangeDates(30, new Date("2026-11-29T10:00:00Z"))).toEqual({ from: "2026-10-31", to: "2026-11-29" });
  });
  it("7 days is today plus six earlier days", () => {
    expect(rangeDates(7, new Date("2026-11-29T23:59:59Z"))).toEqual({ from: "2026-11-23", to: "2026-11-29" });
  });
});

describe("parseRange", () => {
  it("keeps 7, 30 and 90, and reads them back from text", () => {
    expect(parseRange(7)).toBe(7);
    expect(parseRange("90")).toBe(90);
  });
  it("falls back to 30 for any other value", () => {
    expect(parseRange(14)).toBe(30);
    expect(parseRange(undefined)).toBe(30);
    expect(parseRange("")).toBe(30);
  });
});

describe("validateSearch", () => {
  it("defaults the range and leaves projectId absent", () => {
    expect(validateSearch({})).toEqual({ range: 30 });
  });
  it("drops an empty projectId and reads a numeric one as text", () => {
    expect(validateSearch({ range: 90, projectId: "" })).toEqual({ range: 90 });
    expect(validateSearch({ projectId: 42 })).toEqual({ range: 30, projectId: "42" });
  });
});
