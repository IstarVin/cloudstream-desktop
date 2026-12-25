import { describe, expect, it } from "vite-plus/test";
import { heldRepeat, keptByFocus } from "./keys";

const SHORTCUTS = [" ", "k", "f", "m", "j", "l", "N", "P", "s", "c", "5", "Escape"];
const ARROWS = ["ArrowLeft", "ArrowRight", "ArrowUp", "ArrowDown"];
const PAGING = ["Home", "End", "PageUp", "PageDown"];

const kept = (focus: Parameters<typeof keptByFocus>[1]) =>
  [...SHORTCUTS, ...ARROWS, ...PAGING].filter((key) => keptByFocus(key, focus));

describe("keptByFocus", () => {
  it("leaves a focused seek bar only its jumps", () => {
    expect(kept("seek")).toEqual(PAGING);
  });

  it("leaves the volume slider Left, Right and its jumps", () => {
    expect(kept("volume")).toEqual(["ArrowLeft", "ArrowRight", ...PAGING]);
  });

  it("leaves a panel the keys that scroll it", () => {
    expect(kept("panel")).toEqual([...ARROWS, ...PAGING]);
  });

  it("leaves a text field everything but Escape", () => {
    expect(kept("field")).toEqual(
      [...SHORTCUTS, ...ARROWS, ...PAGING].filter((key) => key !== "Escape"),
    );
  });

  it("takes every key otherwise", () => {
    expect(kept("other")).toEqual([]);
  });
});

describe("heldRepeat", () => {
  it("runs a held toggle once", () => {
    for (const key of [" ", "k", "f", "m", "N", "P", "s", "c", "Escape", "0", "9"])
      expect(heldRepeat(key, true), key).toBe(true);
  });

  it("goes on seeking and changing the volume", () => {
    for (const key of [...ARROWS, "j", "l"]) expect(heldRepeat(key, true), key).toBe(false);
  });

  it("lets the first press through", () => {
    for (const key of SHORTCUTS) expect(heldRepeat(key, false), key).toBe(false);
  });

  it("leaves keys that are no shortcut alone", () => {
    for (const key of ["Enter", "Home"]) expect(heldRepeat(key, true), key).toBe(false);
  });
});
