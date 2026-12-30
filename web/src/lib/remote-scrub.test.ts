import { afterEach, beforeEach, describe, expect, it, vi } from "vite-plus/test";
import { remoteScrub } from "./remote-scrub";

describe("remoteScrub", () => {
  beforeEach(() => vi.useFakeTimers());
  afterEach(() => vi.useRealTimers());

  it("sends one request at a time, for the newest point", async () => {
    const sent: (number | undefined)[] = [];
    let answer = () => {};
    const drag = remoteScrub((body) => {
      sent.push(body.seconds);
      return new Promise<void>((resolve) => (answer = resolve));
    });
    drag.move(10, 600);
    drag.move(20, 600);
    await vi.advanceTimersByTimeAsync(500);
    drag.move(30, 600);
    expect(sent).toEqual([10]);
    answer();
    await vi.advanceTimersByTimeAsync(100);
    expect(sent).toEqual([10, 30]);
    drag.stop();
  });

  it("repeats a resting finger's point until the drag is over", async () => {
    const send = vi.fn(async () => {});
    const drag = remoteScrub(send);
    drag.move(10, 600);
    await vi.advanceTimersByTimeAsync(900);
    expect(send).toHaveBeenCalledTimes(1);
    await vi.advanceTimersByTimeAsync(200);
    expect(send).toHaveBeenCalledTimes(2);
    drag.stop();
    await vi.advanceTimersByTimeAsync(5000);
    expect(send).toHaveBeenCalledTimes(2);
  });

  it("stops short of the end", () => {
    const send = vi.fn(async () => {});
    const drag = remoteScrub(send);
    drag.move(600, 600);
    expect(send).toHaveBeenCalledWith({ type: "scrub", seconds: 599 });
    drag.stop();
  });
});
