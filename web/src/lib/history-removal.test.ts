import { describe, expect, it, vi } from "vite-plus/test";
import { HistoryRemovals } from "./history-removal.svelte";

const entry = (url: string) => ({ provider: "Demo", url, title: url });

function setup(remove = vi.fn(async () => {})) {
  const undo: (() => void)[] = [];
  const io = {
    toast: vi.fn((_: ReturnType<typeof entry>, u: () => void) => undo.push(u) - 1),
    dismiss: vi.fn(),
    remove,
    failed: vi.fn(),
  };
  return { io, undo, removals: new HistoryRemovals(io) };
}

describe("HistoryRemovals", () => {
  it("hides at once and deletes only when the toast has gone", async () => {
    const { io, removals } = setup();
    removals.add(entry("one"));
    expect(removals.hides(entry("one"))).toBe(true);
    removals.settle([0]);
    expect(io.remove).not.toHaveBeenCalled();
    removals.settle([]);
    removals.settle([]);
    expect(io.remove.mock.calls).toEqual([[entry("one"), false]]);
    await vi.waitFor(() => expect(removals.hides(entry("one"))).toBe(false));
  });

  it("deletes nothing after Undo", () => {
    const { io, undo, removals } = setup();
    removals.add(entry("one"));
    undo[0]();
    removals.settle([]);
    removals.flush(true);
    expect(removals.hides(entry("one"))).toBe(false);
    expect(io.remove).not.toHaveBeenCalled();
  });

  it("deletes everything waiting when the page is left", () => {
    const { io, removals } = setup();
    removals.add(entry("one"));
    removals.add(entry("two"));
    removals.flush(true);
    expect(io.remove.mock.calls).toEqual([
      [entry("one"), true],
      [entry("two"), true],
    ]);
    expect(io.dismiss.mock.calls).toEqual([[0], [1]]);
  });

  it("drops what is waiting when the history is cleared", () => {
    const { io, removals } = setup();
    removals.add(entry("one"));
    removals.discard();
    removals.settle([]);
    expect(io.remove).not.toHaveBeenCalled();
    expect(removals.hidden).toEqual([]);
  });

  it("brings the entry back when the delete fails", async () => {
    const error = new Error("No");
    const { io, removals } = setup(vi.fn(async () => Promise.reject(error)));
    removals.add(entry("one"));
    removals.settle([]);
    await vi.waitFor(() => expect(io.failed).toHaveBeenCalledWith(error));
    expect(removals.hides(entry("one"))).toBe(false);
  });
});
