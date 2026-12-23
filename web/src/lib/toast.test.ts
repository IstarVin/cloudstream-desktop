import { afterEach, beforeEach, describe, expect, it, vi } from "vite-plus/test";
import { toasts } from "./toast.svelte";

describe("toasts", () => {
  beforeEach(() => vi.useFakeTimers());
  afterEach(() => {
    for (const t of toasts.items) toasts.dismiss(t.id);
    vi.useRealTimers();
  });

  const show = () => {
    toasts.show("Saved");
    return toasts.items.at(-1)!.id;
  };

  it("goes away on its own, sooner than one with an action or an error", () => {
    show();
    toasts.show("Queued", false, { label: "View", href: "/downloads" });
    toasts.error(new Error("No"));
    vi.advanceTimersByTime(3000);
    expect(toasts.items.map((t) => t.text)).toEqual(["Queued", "No"]);
    vi.advanceTimersByTime(3000);
    expect(toasts.items).toEqual([]);
  });

  it("keeps the time that was left while held", () => {
    const id = show();
    vi.advanceTimersByTime(1000);
    toasts.pause(id, "pointer");
    vi.advanceTimersByTime(60_000);
    expect(toasts.items).toHaveLength(1);
    toasts.resume(id, "pointer");
    vi.advanceTimersByTime(1999);
    expect(toasts.items).toHaveLength(1);
    vi.advanceTimersByTime(1);
    expect(toasts.items).toEqual([]);
  });

  it("leaves at least a second after being held", () => {
    const id = show();
    vi.advanceTimersByTime(2900);
    toasts.pause(id, "focus");
    toasts.resume(id, "focus");
    vi.advanceTimersByTime(999);
    expect(toasts.items).toHaveLength(1);
    vi.advanceTimersByTime(1);
    expect(toasts.items).toEqual([]);
  });

  it("waits for both the pointer and focus to leave", () => {
    for (const [first, second] of [
      ["pointer", "focus"],
      ["focus", "pointer"],
    ] as const) {
      const id = show();
      toasts.pause(id, first);
      toasts.pause(id, second);
      toasts.resume(id, first);
      vi.advanceTimersByTime(60_000);
      expect(toasts.items.map((t) => t.held)).toEqual([[second]]);
      toasts.resume(id, second);
      vi.advanceTimersByTime(3000);
      expect(toasts.items).toEqual([]);
    }
  });

  it("stays dismissed", () => {
    const id = show();
    toasts.pause(id, "pointer");
    toasts.dismiss(id);
    expect(toasts.items).toEqual([]);
    toasts.resume(id, "pointer");
    expect(vi.getTimerCount()).toBe(0);
  });
});
