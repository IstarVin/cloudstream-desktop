import { afterEach, beforeEach, describe, expect, it, vi } from "vite-plus/test";
import { streamDownloads } from "./api";

class FakeEventSource {
  static CLOSED = 2;
  static all: FakeEventSource[] = [];
  readyState = 1;
  onopen?: () => void;
  onerror?: () => void;
  private listeners = new Map<string, (e: { data: string }) => void>();
  constructor() {
    FakeEventSource.all.push(this);
  }
  addEventListener(type: string, fn: (e: { data: string }) => void) {
    this.listeners.set(type, fn);
  }
  emit(type: string, data = "{}") {
    this.listeners.get(type)?.({ data });
  }
  close() {
    this.readyState = FakeEventSource.CLOSED;
  }
}

describe("streamDownloads", () => {
  beforeEach(() => {
    vi.useFakeTimers();
    FakeEventSource.all = [];
    vi.stubGlobal("EventSource", FakeEventSource);
  });
  afterEach(() => {
    vi.useRealTimers();
    vi.unstubAllGlobals();
  });

  it("stays on a connection that keeps pinging", () => {
    const up = vi.fn();
    const stop = streamDownloads(() => {}, up);
    FakeEventSource.all[0].onopen?.();
    for (let i = 0; i < 10; i++) {
      vi.advanceTimersByTime(15_000);
      FakeEventSource.all[0].emit("ping");
    }
    expect(FakeEventSource.all).toHaveLength(1);
    expect(up.mock.calls).toEqual([[true]]);
    stop();
  });

  it("replaces a connection that went silent", () => {
    const up = vi.fn();
    const stop = streamDownloads(() => {}, up);
    FakeEventSource.all[0].onopen?.();
    vi.advanceTimersByTime(42_000);
    expect(up.mock.calls).toEqual([[true], [false]]);
    expect(FakeEventSource.all).toHaveLength(2);
    expect(FakeEventSource.all[0].readyState).toBe(FakeEventSource.CLOSED);
    stop();
    vi.advanceTimersByTime(120_000);
    expect(FakeEventSource.all).toHaveLength(2);
  });
});
