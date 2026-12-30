import { afterEach, beforeEach, describe, expect, it, vi } from "vite-plus/test";
import { holdGesture, playerGestures, type GestureHandlers } from "./gestures";

/** A 1000×500 surface, with just what the gestures use of an element. */
class Surface extends EventTarget {
  captured: number[] = [];
  getBoundingClientRect() {
    return { left: 0, top: 0, right: 1000, bottom: 500, width: 1000, height: 500 };
  }
  setPointerCapture(id: number) {
    this.captured.push(id);
  }
}

function setup() {
  const calls: unknown[][] = [];
  const log =
    (name: string) =>
    (...args: unknown[]) =>
      void calls.push([name, ...args]);
  const handlers: GestureHandlers = {
    tap: log("tap"),
    doubleCenter: log("doubleCenter"),
    sideTap: log("sideTap"),
    holdStart: log("holdStart"),
    holdSwipe: log("holdSwipe"),
    holdEnd: log("holdEnd"),
    scrub: log("scrub"),
    vertical: log("vertical"),
    options: () => ({ swipeSeek: true, vertical: true }),
  };
  const node = new Surface();
  const cleanup = playerGestures(handlers)(node as unknown as HTMLElement);
  const send = (type: string, x = 500, y = 250, pointerType = "touch") =>
    void node.dispatchEvent(
      Object.assign(new Event(type), {
        button: 0,
        pointerId: 7,
        pointerType,
        clientX: x,
        clientY: y,
      }),
    );
  return { node, calls, cleanup, send };
}

beforeEach(() => vi.useFakeTimers());
afterEach(() => vi.useRealTimers());

describe("playerGestures", () => {
  it("reports a tap once it can't become a double tap", () => {
    const { calls, send } = setup();
    send("pointerdown");
    send("pointerup");
    expect(calls).toEqual([]);
    vi.advanceTimersByTime(300);
    expect(calls).toEqual([["tap", "touch"]]);
  });

  it("reports double taps by side instead of single ones", () => {
    const { calls, send } = setup();
    for (const x of [500, 500, 900, 900, 900]) {
      send("pointerdown", x);
      send("pointerup", x);
      vi.advanceTimersByTime(100);
    }
    vi.advanceTimersByTime(300);
    expect(calls).toEqual([
      ["doubleCenter", "touch"],
      ["sideTap", 1],
      ["sideTap", 1],
    ]);
  });

  it("holds until released, capturing the pointer", () => {
    const { node, calls, send } = setup();
    send("pointerdown");
    vi.advanceTimersByTime(500);
    expect(node.captured).toEqual([7]);
    send("pointerup");
    vi.advanceTimersByTime(300);
    expect(calls).toEqual([["holdStart"], ["holdEnd"]]);
  });

  it("reports each swipe of a held finger once, from where it last turned", () => {
    const { calls, send } = setup();
    send("pointerdown", 500, 250);
    vi.advanceTimersByTime(500);
    send("pointermove", 500, 220);
    send("pointermove", 500, 200);
    send("pointermove", 500, 150);
    send("pointermove", 500, 190);
    send("pointermove", 500, 200);
    send("pointerup", 500, 200);
    expect(calls).toEqual([
      ["holdStart"],
      ["holdSwipe", "up"],
      ["holdSwipe", "up"],
      ["holdSwipe", "down"],
      ["holdEnd"],
    ]);
  });

  it("commits a horizontal drag where it is released", () => {
    const { node, calls, send } = setup();
    send("pointerdown", 500);
    send("pointermove", 600);
    send("pointerup", 750);
    expect(node.captured).toEqual([7]);
    expect(calls).toEqual([
      ["scrub", 0.1, false],
      ["scrub", 0.25, true],
    ]);
  });

  it("sends a cancelled scrub back to where it began", () => {
    const { calls, send } = setup();
    send("pointerdown", 500);
    send("pointermove", 600);
    send("pointercancel", 600);
    expect(calls.at(-1)).toEqual(["scrub", 0, true]);
  });

  it("ends a cancelled hold and ignores a cancelled tap", () => {
    const { calls, send } = setup();
    send("pointerdown");
    send("pointercancel");
    vi.advanceTimersByTime(1000);
    expect(calls).toEqual([]);
    send("pointerdown");
    vi.advanceTimersByTime(500);
    send("pointercancel");
    expect(calls).toEqual([["holdStart"], ["holdEnd"]]);
  });

  it("ends a hold when the surface goes away", () => {
    const { calls, cleanup, send } = setup();
    send("pointerdown");
    vi.advanceTimersByTime(500);
    cleanup();
    send("pointerup");
    expect(calls).toEqual([["holdStart"], ["holdEnd"]]);
  });

  it("cancels a scrub when the surface goes away", () => {
    const { calls, cleanup, send } = setup();
    send("pointerdown", 500);
    send("pointermove", 600);
    cleanup();
    expect(calls).toEqual([
      ["scrub", 0.1, false],
      ["scrub", 0, true],
    ]);
  });

  it("ends a vertical swipe when the surface goes away", () => {
    const { calls, cleanup, send } = setup();
    send("pointerdown", 900, 250);
    send("pointermove", 900, 200);
    cleanup();
    expect(calls).toEqual([
      ["vertical", 1, 0.1, false],
      ["vertical", 1, 0, true],
    ]);
  });

  it("leaves nothing pending after cleanup", () => {
    const { calls, cleanup, send } = setup();
    send("pointerdown");
    send("pointerup");
    cleanup();
    vi.advanceTimersByTime(1000);
    send("pointerdown");
    cleanup();
    vi.advanceTimersByTime(1000);
    expect(calls).toEqual([]);
  });
});

describe("holdGesture", () => {
  function setup() {
    const calls: unknown[][] = [];
    const node = new Surface();
    const cleanup = holdGesture({
      holdStart: () => void calls.push(["start"]),
      holdSwipe: (direction) => void calls.push(["swipe", direction]),
      holdEnd: () => void calls.push(["end"]),
    })(node as unknown as HTMLElement);
    const send = (type: string, y = 250) => {
      const event = Object.assign(new Event(type, { cancelable: true }), {
        button: 0,
        pointerId: 7,
        clientX: 500,
        clientY: y,
      });
      node.dispatchEvent(event);
      return event;
    };
    return { calls, cleanup, send };
  }

  it("holds, swipes and lets go, keeping the page still meanwhile", () => {
    const { calls, send } = setup();
    send("pointerdown");
    expect(send("touchmove").defaultPrevented).toBe(false);
    vi.advanceTimersByTime(500);
    expect(send("touchmove").defaultPrevented).toBe(true);
    send("pointermove", 200);
    send("pointermove", 250);
    send("pointerup");
    expect(calls).toEqual([["start"], ["swipe", "up"], ["swipe", "down"], ["end"]]);
  });

  it("leaves a drag to the page", () => {
    const { calls, send } = setup();
    send("pointerdown");
    send("pointermove", 200);
    vi.advanceTimersByTime(1000);
    send("pointerup");
    expect(calls).toEqual([]);
  });

  it("ends a hold when what it is on goes away", () => {
    const { calls, cleanup, send } = setup();
    send("pointerdown");
    vi.advanceTimersByTime(500);
    cleanup();
    expect(calls).toEqual([["start"], ["end"]]);
  });
});
