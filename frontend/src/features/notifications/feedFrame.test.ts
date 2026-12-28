import { describe, expect, test } from "vitest";
import { unreadFrom } from "./feedFrame";

const page = { items: [], nextCursor: null, unreadCount: 1 };

describe("unreadFrom", () => {
  test("unreadFrom_prefersFrameOverPage", () => {
    expect(unreadFrom({ seq: 2, unreadCount: 4, latest: null }, page)).toBe(4);
  });

  test("unreadFrom_zeroFrameCountIsNotReplacedByThePage", () => {
    expect(unreadFrom({ seq: 3, unreadCount: 0, latest: null }, page)).toBe(0);
  });

  test("unreadFrom_fallsBackToPage_thenZero", () => {
    expect(unreadFrom(undefined, page)).toBe(1);
    expect(unreadFrom(undefined, undefined)).toBe(0);
  });
});
