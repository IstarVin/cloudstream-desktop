import { goto } from "$app/navigation";
import { page } from "$app/state";
import { createQuery, useQueryClient } from "@tanstack/svelte-query";
import { createContext } from "svelte";
import { MediaQuery } from "svelte/reactivity";
import { api } from "../api";
import { toasts } from "../toast.svelte";
import type { Settings, SourceProfile } from "../types";
import { urlKey } from "../view-state";
import { SettingsSaver } from "./saver";

const KEY = ["settings"];

/**
 * Edits to a source profile that aren't saved yet, and the saved profile they started from. Kept here so opening another
 * page doesn't lose them.
 */
export const profileDraft = $state<{ value: SourceProfile | null; base: SourceProfile | null }>({
  value: null,
  base: null,
});

/** The page each settings page was opened from, so its Back button can step back instead of piling up history. */
const openedFrom = new Map<string, string>();

/** What every settings page shares: the server's settings and status, saving, and which layout is on screen. */
export class SettingsStore {
  private readonly client = useQueryClient();
  /** The list and the open page sit side by side; below this, the list opens each page on its own. */
  private readonly sideBySide = new MediaQuery("min-width: 1080px");

  readonly settings = createQuery(() => ({ queryKey: KEY, queryFn: api.settings }));
  readonly status = createQuery(() => ({
    queryKey: ["status"],
    queryFn: api.status,
    refetchInterval: 3000,
  }));

  saveState = $state<"idle" | "saving" | "saved">("idle");
  private savedTimer: ReturnType<typeof setTimeout> | undefined;

  private readonly saver = new SettingsSaver({
    read: () => this.client.getQueryData<Settings>(KEY),
    show: (s) => this.client.setQueryData(KEY, s),
    send: api.saveSettings,
  });

  get wide() {
    return this.sideBySide.current;
  }

  /** Saves a change; it shows at once and goes back, with a message, if the server refuses it. */
  save = async (patch: Partial<Settings>): Promise<boolean> => {
    clearTimeout(this.savedTimer);
    this.saveState = "saving";
    // A refetch already on its way would bring back the old value.
    void this.client.cancelQueries({ queryKey: KEY });
    try {
      await this.saver.save(patch);
      if (!this.saver.busy) {
        this.saveState = "saved";
        this.savedTimer = setTimeout(() => (this.saveState = "idle"), 2500);
      }
      return true;
    } catch (e) {
      if (!this.saver.busy) this.saveState = "idle";
      toasts.error(e);
      return false;
    }
  };

  /**
   * Asks again for everything that failed, not only what the pressed "Try again" is about: a server that was away failed
   * all of it.
   */
  retry = () =>
    void this.client.refetchQueries({
      type: "active",
      predicate: (query) => query.state.status === "error",
    });

  /** Remembers how a page was reached; stepping through history keeps what was known. */
  opened(from: URL | undefined, to: URL | undefined, type: string) {
    if (from && to && type !== "popstate") openedFrom.set(urlKey(to), urlKey(from));
  }

  /** Goes up to [href]: a step back when that is where this page was opened from, else in place of this page. */
  up(href: string) {
    if (openedFrom.get(urlKey(page.url)) === href) history.back();
    else void goto(href, { replace: true });
  }

  /** Follows a Back link. */
  back = (event: MouseEvent, href: string) => {
    if (event.metaKey || event.ctrlKey || event.shiftKey || event.button) return;
    event.preventDefault();
    this.up(href);
  };
}

export const [useSettings, setSettings] = createContext<SettingsStore>();
