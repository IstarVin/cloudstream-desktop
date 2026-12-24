import { describe, expect, it } from "vite-plus/test";
import type { Settings } from "../types";
import { SettingsSaver } from "./saver";

const base = { autoplay_best: true, autoplay_next: true, download_concurrent: 2 } as Settings;

/** A server whose answers are released by hand, so tests decide what arrives when. */
function setup() {
  let stored = base;
  const shown: Settings[] = [];
  const waiting: { patch: Partial<Settings>; ok: () => void; fail: () => void }[] = [];
  const saver = new SettingsSaver({
    read: () => shown.at(-1) ?? base,
    show: (s) => shown.push(s),
    send: (patch) =>
      new Promise((resolve, reject) =>
        waiting.push({
          patch,
          ok: () => resolve((stored = { ...stored, ...patch })),
          fail: () => reject(new Error("offline")),
        }),
      ),
  });
  return { saver, shown, waiting };
}
const flush = () => new Promise((resolve) => setTimeout(resolve));

describe("SettingsSaver", () => {
  it("shows a change before the server answers", async () => {
    const { saver, shown, waiting } = setup();
    const save = saver.save({ autoplay_best: false });
    expect(shown.at(-1)?.autoplay_best).toBe(false);
    expect(saver.busy).toBe(true);
    await flush();
    waiting[0].ok();
    await save;
    expect(shown.at(-1)).toEqual({ ...base, autoplay_best: false });
    expect(saver.busy).toBe(false);
  });

  it("goes back to the stored value when a save fails", async () => {
    const { saver, shown, waiting } = setup();
    const save = saver.save({ autoplay_best: false });
    await flush();
    waiting[0].fail();
    await expect(save).rejects.toThrow("offline");
    expect(shown.at(-1)).toEqual(base);
  });

  it("sends one patch at a time and keeps showing the ones still waiting", async () => {
    const { saver, shown, waiting } = setup();
    const first = saver.save({ autoplay_best: false });
    const second = saver.save({ download_concurrent: 5 });
    await flush();
    expect(waiting.map((w) => w.patch)).toEqual([{ autoplay_best: false }]);
    waiting[0].ok();
    await first;
    expect(shown.at(-1)).toMatchObject({ autoplay_best: false, download_concurrent: 5 });
    await flush();
    waiting[1].ok();
    await second;
    expect(shown.at(-1)).toMatchObject({ autoplay_best: false, download_concurrent: 5 });
  });

  it("drops only the patch that failed", async () => {
    const { saver, shown, waiting } = setup();
    const first = saver.save({ autoplay_best: false });
    const second = saver.save({ download_concurrent: 5 });
    await flush();
    waiting[0].fail();
    await expect(first).rejects.toThrow();
    expect(shown.at(-1)).toMatchObject({ autoplay_best: true, download_concurrent: 5 });
    await flush();
    waiting[1].ok();
    await second;
    expect(shown.at(-1)).toMatchObject({ autoplay_best: true, download_concurrent: 5 });
  });
});
