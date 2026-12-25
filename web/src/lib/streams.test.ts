import { afterEach, beforeEach, describe, expect, it, vi } from "vite-plus/test";
import { castSocket, streamLinks, streamSearch } from "./api";
import { content } from "./nsfw.svelte";

/** EventSource stand-in: tests push server events with `emit`. */
class FakeEventSource {
  static last: FakeEventSource;
  private listeners = new Map<string, ((e: Event) => void)[]>();
  closed = false;

  constructor(readonly url: string) {
    FakeEventSource.last = this;
  }

  addEventListener(type: string, fn: (e: Event) => void) {
    this.listeners.set(type, [...(this.listeners.get(type) ?? []), fn]);
  }

  /** A named server event with data, or (no data) a connection error like the browser's. */
  emit(type: string, data?: unknown) {
    const e =
      data === undefined ? new Event(type) : new MessageEvent(type, { data: JSON.stringify(data) });
    for (const fn of this.listeners.get(type) ?? []) fn(e);
  }

  close() {
    this.closed = true;
  }
}

beforeEach(() => vi.stubGlobal("EventSource", FakeEventSource));
afterEach(() => vi.unstubAllGlobals());

describe("streamSearch", () => {
  it("limits a scoped search to the selected provider", () => {
    streamSearch("dune", { results: vi.fn(), error: vi.fn(), done: vi.fn() }, "Source & More");
    expect(FakeEventSource.last.url).toBe("/api/search?q=dune&providers=Source+%26+More");
  });

  it("delivers results and per-provider errors until done", () => {
    const results = vi.fn();
    const errors = vi.fn();
    const done = vi.fn();
    streamSearch("dune part 2", { results, error: errors, done });
    const es = FakeEventSource.last;
    expect(es.url).toBe("/api/search?q=dune+part+2");

    es.emit("results", { provider: "Dulo", items: [{ name: "Dune" }] });
    es.emit("error", { provider: "Movy", error: "Timed out" });
    expect(results).toHaveBeenCalledWith("Dulo", [{ name: "Dune" }]);
    expect(errors).toHaveBeenCalledWith("Movy", "Timed out");
    expect(es.closed).toBe(false);

    es.emit("done", {});
    expect(done).toHaveBeenCalledOnce();
    expect(es.closed).toBe(true);
  });

  it("carries this device's NSFW choice only once one is made", () => {
    try {
      content.setShowNsfw(true);
      streamSearch("x", { results: vi.fn(), error: vi.fn(), done: vi.fn() });
      expect(FakeEventSource.last.url).toBe("/api/search?q=x&nsfw=1");
      content.setShowNsfw(false);
      streamSearch("x", { results: vi.fn(), error: vi.fn(), done: vi.fn() });
      expect(FakeEventSource.last.url).toBe("/api/search?q=x&nsfw=0");
    } finally {
      content.setShowNsfw(null);
    }
    streamSearch("x", { results: vi.fn(), error: vi.fn(), done: vi.fn() });
    expect(FakeEventSource.last.url).toBe("/api/search?q=x");
  });

  it("finishes instead of reconnecting when the connection drops", () => {
    const done = vi.fn();
    streamSearch("x", { results: vi.fn(), error: vi.fn(), done });
    FakeEventSource.last.emit("error");
    expect(done).toHaveBeenCalledOnce();
    expect(FakeEventSource.last.closed).toBe(true);
  });
});

describe("streamLinks", () => {
  it("tells a connection that was lost from a complete answer, to those who ask", () => {
    const handlers = { link: vi.fn(), subtitle: vi.fn(), error: vi.fn(), done: vi.fn() };
    const lost = vi.fn();
    streamLinks("Dulo", "x", { ...handlers, lost });
    FakeEventSource.last.emit("error");
    expect([lost.mock.calls.length, handlers.done.mock.calls.length]).toEqual([1, 0]);
    expect(FakeEventSource.last.closed).toBe(true);
    streamLinks("Dulo", "x", handlers);
    FakeEventSource.last.emit("error");
    expect(handlers.done).toHaveBeenCalledOnce();
  });

  it("delivers links, subtitles and the provider's error", () => {
    const link = vi.fn();
    const subtitle = vi.fn();
    const error = vi.fn();
    const done = vi.fn();
    streamLinks("Dulo", '{"id":1}', { link, subtitle, error, done });
    const es = FakeEventSource.last;
    expect(es.url).toBe("/api/links?provider=Dulo&data=%7B%22id%22%3A1%7D");

    es.emit("link", { id: "l1", source: "Dulo Pickle" });
    es.emit("subtitle", { id: "s1", lang: "English" });
    es.emit("error", { error: "Needs Chromium" });
    es.emit("done", {});
    expect(link).toHaveBeenCalledWith({ id: "l1", source: "Dulo Pickle" });
    expect(subtitle).toHaveBeenCalledWith({ id: "s1", lang: "English" });
    expect(error).toHaveBeenCalledWith("Needs Chromium");
    expect(done).toHaveBeenCalledOnce();
  });
});

describe("castSocket", () => {
  class FakeWebSocket {
    static all: FakeWebSocket[] = [];
    readyState = 0;
    sent: string[] = [];
    onopen: (() => void) | null = null;
    onmessage: ((e: { data: string }) => void) | null = null;
    onclose: ((e: { reason: string }) => void) | null = null;
    constructor(readonly url: string) {
      FakeWebSocket.all.push(this);
    }
    send(data: string) {
      this.sent.push(data);
    }
    open() {
      this.readyState = 1;
      this.onopen?.();
    }
    close(reason = "") {
      this.readyState = 3;
      this.onclose?.({ reason });
    }
  }

  let visibility: EventTarget & { visibilityState: string };
  beforeEach(() => {
    FakeWebSocket.all = [];
    visibility = Object.assign(new EventTarget(), { visibilityState: "visible" });
    vi.stubGlobal("document", visibility);
    vi.useFakeTimers();
    vi.stubGlobal("WebSocket", FakeWebSocket);
    vi.stubGlobal("location", { protocol: "http:", host: "192.168.1.5:6969" });
  });
  afterEach(() => vi.useRealTimers());

  const hello = { type: "hello", id: "me", name: "Firefox", kind: "web", receiver: true } as const;

  it("says hello on every connect, passes frames, reconnects and stays closed once stopped", () => {
    const frames = vi.fn();
    const open = vi.fn();
    const sock = castSocket(() => hello, frames, open);
    const first = FakeWebSocket.all[0];
    expect(first.url).toBe("ws://192.168.1.5:6969/api/cast");

    sock.send({ type: "state", state: {} as never });
    expect(first.sent).toEqual([]); // not open yet

    first.open();
    expect(JSON.parse(first.sent[0])).toEqual(hello);
    expect(open).toHaveBeenLastCalledWith(true);
    first.onmessage?.({ data: JSON.stringify({ type: "devices", devices: [] }) });
    expect(frames).toHaveBeenCalledWith({ type: "devices", devices: [] });

    first.close();
    expect(open).toHaveBeenLastCalledWith(false);
    vi.advanceTimersByTime(1500);
    expect(FakeWebSocket.all).toHaveLength(2);
    FakeWebSocket.all[1].open();
    expect(JSON.parse(FakeWebSocket.all[1].sent[0])).toEqual(hello);

    sock.stop();
    vi.advanceTimersByTime(5000);
    expect(FakeWebSocket.all).toHaveLength(2);
  });

  it("waits for a replaced tab to become visible before reconnecting", () => {
    const sock = castSocket(() => hello, vi.fn(), vi.fn());
    FakeWebSocket.all[0].open();
    FakeWebSocket.all[0].close("Replaced by a newer connection");
    vi.advanceTimersByTime(5000);
    expect(FakeWebSocket.all).toHaveLength(1);

    visibility.visibilityState = "hidden";
    visibility.dispatchEvent(new Event("visibilitychange"));
    expect(FakeWebSocket.all).toHaveLength(1);
    visibility.visibilityState = "visible";
    visibility.dispatchEvent(new Event("visibilitychange"));
    expect(FakeWebSocket.all).toHaveLength(2);

    FakeWebSocket.all[1].open();
    FakeWebSocket.all[1].close("Replaced by a newer connection");
    sock.stop();
    visibility.dispatchEvent(new Event("visibilitychange"));
    vi.advanceTimersByTime(5000);
    expect(FakeWebSocket.all).toHaveLength(2);
  });
});
