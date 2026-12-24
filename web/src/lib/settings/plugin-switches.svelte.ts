import type { QueryClient } from "@tanstack/svelte-query";
import { api } from "../api";
import { switchOutcome } from "../plugins";
import { toasts } from "../toast.svelte";
import type { PluginInfo, Settings } from "../types";

type Save = (patch: Partial<Settings>) => Promise<boolean>;

/**
 * Turns plugins on and off. The server saves the choice first and loads or unloads the plugins after it has answered, so
 * each switch keeps the state asked for until its plugin has settled.
 */
class PluginSwitches {
  /** The state each plugin is being switched to, by id. */
  changes = $state<Record<string, boolean>>({});

  constructor(private readonly client: QueryClient) {}

  get busy() {
    return Object.keys(this.changes).length > 0;
  }

  async set(plugins: PluginInfo[], on: boolean, save: Save) {
    const targets = plugins.filter((p) => this.changes[p.id] === undefined);
    if (!targets.length) return;
    for (const p of targets) this.changes[p.id] = on;
    const failed: string[] = [];
    try {
      if (targets.length === 1) await api.setPluginEnabled(targets[0].id, on);
      else if (!(await this.setAll(targets, on, save))) return;
      await this.follow(targets, on, failed);
      this.report(targets, on, failed);
    } catch (e) {
      toasts.error(e);
    } finally {
      for (const p of targets) delete this.changes[p.id];
      // Provider lists and settings must reflect the completed operation too.
      void this.client.invalidateQueries();
    }
  }

  /** One request for all of them: the server reads and writes the whole list, so parallel ones would undo each other. */
  private async setAll(targets: PluginInfo[], on: boolean, save: Save) {
    const settings = await api.settings();
    const ids = new Set(settings.enabled_plugins);
    for (const p of targets) {
      if (on) ids.add(p.id);
      else ids.delete(p.id);
    }
    return save({ enabled_plugins: [...ids].sort() });
  }

  private async follow(targets: PluginInfo[], on: boolean, failed: string[]) {
    const waiting = new Map(targets.map((p) => [p.id, p.name]));
    const deadline = Date.now() + 120_000 + targets.length * 10_000;
    for (;;) {
      const [list, status] = await Promise.all([api.plugins(), api.status()]);
      this.client.setQueryData(["plugins"], list);
      this.client.setQueryData(["status"], status);
      for (const [id, name] of waiting) {
        const plugin = list.find((p) => p.id === id);
        const worked = switchOutcome(plugin, on, status.building);
        if (worked === null) continue;
        waiting.delete(id);
        delete this.changes[id];
        if (!worked) failed.push(name);
      }
      if (!waiting.size) return;
      if (Date.now() > deadline)
        throw new Error(
          "The server is taking longer than expected. Reload this page to check on it.",
        );
      await new Promise((resolve) => setTimeout(resolve, 750));
    }
  }

  private report(targets: PluginInfo[], on: boolean, failed: string[]) {
    const done = targets.length - failed.length;
    const what = targets.length === 1 ? targets[0].name : `${done} plugins`;
    if (!failed.length) toasts.show(`${what} turned ${on ? "on" : "off"}`);
    else if (!done) toasts.show(`Couldn't turn ${on ? "on" : "off"} ${failed.join(", ")}`, true);
    else
      toasts.show(`${what} turned ${on ? "on" : "off"}`, true, undefined, {
        detail: `${failed.join(", ")} couldn't be loaded.`,
      });
  }
}

let shared: PluginSwitches | undefined;

/** The same for every visit to the settings, so leaving the page doesn't lose a switch that is still at work. */
export const pluginSwitches = (client: QueryClient) => (shared ??= new PluginSwitches(client));
