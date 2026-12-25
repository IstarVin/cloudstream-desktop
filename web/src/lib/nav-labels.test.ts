import { describe, expect, test } from "vite-plus/test";
import { NavLabels } from "./nav-labels.svelte";

const at = (...ys: number[]) => {
  const labels = new NavLabels();
  for (const y of ys) labels.scrolled(y, 1000);
  return labels;
};

describe("NavLabels", () => {
  test("hides the names after 60px down, in however many steps", () => {
    expect(at(0, 59).hidden).toBe(false);
    expect(at(0, 20, 40, 60).hidden).toBe(true);
  });

  test("starts counting again after a turn", () => {
    expect(at(0, 40, 35, 80).hidden).toBe(false);
  });

  test("shows them on the way up, but not for a tremble", () => {
    expect(at(0, 200, 195).hidden).toBe(true);
    expect(at(0, 200, 195, 188).hidden).toBe(false);
    expect(at(0, 60, 5, 0).hidden).toBe(false);
  });

  test("ignores the bounce past the end of the page", () => {
    expect(at(0, 1000, 1060, 1000).hidden).toBe(true);
  });

  test("a page opened where it was left keeps its names", () => {
    const labels = at(0, 200);
    labels.reset();
    expect(labels.hidden).toBe(false);
    labels.scrolled(500, 1000);
    expect(labels.hidden).toBe(false);
    labels.scrolled(560, 1000);
    expect(labels.hidden).toBe(true);
  });
});
