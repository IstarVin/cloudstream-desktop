import { beforeEach, describe, expect, it, vi } from "vitest";
import { fakeBrowser } from "wxt/testing/fake-browser";
import background from "../entrypoints/background";
import * as store from "./storage";

const MINUTE = 60_000;
const settled = () => new Promise((r) => setTimeout(r, 50));

describe("the background worker", () => {
  let asked: string[];

  beforeEach(async () => {
    fakeBrowser.reset();
    // Not part of the fake browser.
    Object.assign(fakeBrowser, {
      contextMenus: {
        removeAll: async () => {},
        create: (_: unknown, done: () => void) => done(),
        onClicked: { addListener: () => {} },
      },
    });
    Object.assign(fakeBrowser.action, {
      setBadgeBackgroundColor: async () => {},
      setBadgeTextColor: async () => {},
      setBadgeText: async () => {},
      setTitle: async () => {},
    });
    asked = [];
    vi.stubGlobal("fetch", async (input: string) => {
      asked.push(new URL(input).pathname);
      return new Response("[]");
    });
    await store.serverUrl.setValue("https://s");
    await store.token.setValue("tok");
  });

  const listFrom = (minutesAgo: number) =>
    store.providers.setValue({ list: [], fetchedAt: Date.now() - minutesAgo * MINUTE });

  it("asks the server nothing when it wakes with a recent provider list", async () => {
    await listFrom(5);
    background.main();
    await settled();
    expect(asked).toEqual([]);
  });

  it("fetches a missing or old list when it wakes", async () => {
    background.main();
    await settled();
    expect(asked).toEqual(["/api/providers"]);
    await listFrom(31);
    background.main();
    await settled();
    expect(asked).toEqual(["/api/providers", "/api/providers"]);
  });

  it("keeps one alarm, whose time a new start doesn't push back", async () => {
    await listFrom(5);
    background.main();
    await settled();
    const [first, ...others] = await fakeBrowser.alarms.getAll();
    expect(first?.name).toBe("providers");
    expect(others).toEqual([]);
    background.main();
    await settled();
    expect((await fakeBrowser.alarms.getAll())[0]?.scheduledTime).toBe(first?.scheduledTime);
  });

  it("fetches once when the alarm is what woke it", async () => {
    await listFrom(30);
    background.main();
    await fakeBrowser.alarms.onAlarm.trigger({
      name: "providers",
      scheduledTime: Date.now(),
      persistAcrossSessions: true,
    });
    await settled();
    expect(asked).toEqual(["/api/providers"]);
  });
});
