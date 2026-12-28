import { api, streamLinks } from "./api";
import { cast } from "./cast.svelte";
import { downloads } from "./downloads.svelte";
import { playTarget } from "./play-target.svelte";
import { player } from "./player.svelte";
import { DOWNLOADED_SOURCE } from "./ranking";
import { awaitServer } from "./reconnect";
import { toasts } from "./toast.svelte";
import type { Details, Link, Subtitle } from "./types";
import { webPlayer } from "./web-player.svelte";

export interface Target {
  provider: string;
  url: string;
  data: string;
  title: string;
  label: string | null;
  /** The title's details when the caller has them, so the browser player needn't load them again. */
  details?: Details;
}

/** One episode's links and subtitles, as the server finds them. */
export class SourceList {
  links = $state<Link[]>([]);
  subtitles = $state<Subtitle[]>([]);
  done = $state(false);
  error = $state<string | null>(null);
  /** The server can't be reached; it's asked again as soon as it answers. */
  away = $state(false);
  /** Subtitles ticked in the sheet. */
  chosenSubs = $state<string[]>([]);
  /** When the server was last asked. */
  loadedAt = 0;
  /** The download state the links were last loaded again for, so a link the server won't offer is asked for once. */
  reloadedFor: string | null = null;
  private stop: (() => void) | null = null;
  /** Counts the times the server was asked; what comes of an earlier one no longer matters. */
  private asked = 0;
  /** The server was asked again because its answer had broken off, though it was there. */
  private askedAgain = false;

  constructor(
    readonly provider: string,
    readonly data: string,
  ) {}

  isFor(t: { provider: string; data: string }) {
    return this.provider === t.provider && this.data === t.data;
  }

  /** Asks the server for them, again if need be. It may answer with links it found a while ago unless [fresh]. */
  load(fresh = false) {
    this.askedAgain = false;
    this.ask(fresh);
  }

  private ask(fresh: boolean) {
    this.close();
    this.links = [];
    this.subtitles = [];
    this.chosenSubs = [];
    this.done = false;
    this.error = null;
    this.away = false;
    this.loadedAt = Date.now();
    this.stop = streamLinks(
      this.provider,
      this.data,
      {
        link: (l) => this.links.push(l),
        subtitle: (s) => {
          this.subtitles.push(s);
          this.subtitleArrived();
        },
        error: (m) => (this.error = m),
        lost: () => void this.onLost(),
        done: () => this.finish(),
      },
      fresh,
    );
  }

  private finish() {
    this.done = true;
    // Subtitles not labelled for the link's source only count once every link is in.
    this.subtitleArrived();
  }

  private subtitleArrived() {
    if (webPlayer.list === this) webPlayer.onSubtitleArrived();
  }

  /** The answer broke off, or there was none. That doesn't mean there are no links: the server is asked again. */
  private async onLost() {
    const { asked } = this;
    const server = await awaitServer(
      () => asked === this.asked,
      () => (this.away = true),
    );
    if (!server) return;
    if (server === "there" && this.askedAgain) {
      this.error ??= "Couldn't load the links";
      this.finish();
      return;
    }
    this.askedAgain ||= server === "there";
    this.ask(false);
  }

  close() {
    this.asked++;
    this.stop?.();
  }
}

/**
 * The sources sheet: opens on Play, streams the episode's links as they arrive and lets you switch. With mpv the
 * server plays and auto-picks; in the browser the web player does, from its own list, which the sheet shares while it
 * is about the same episode.
 */
class Sources {
  open = $state(false);
  /** What a link picked in the sheet is for. */
  purpose = $state<"play" | "download">("play");
  target = $state<Target | null>(null);
  list = $state.raw<SourceList | null>(null);

  get links() {
    return this.list?.links ?? [];
  }
  get subtitles() {
    return this.list?.subtitles ?? [];
  }
  get done() {
    return this.list?.done ?? false;
  }
  get error() {
    return this.list?.error ?? null;
  }
  get chosenSubs() {
    return this.list?.chosenSubs ?? [];
  }
  set chosenSubs(ids: string[]) {
    if (this.list) this.list.chosenSubs = ids;
  }

  /** Starts playback of an episode on this device's player (or the device it casts to) and shows its sources. */
  async play(t: Target, startAt?: number) {
    await playTarget.refresh();
    const target = playTarget.effective;
    if (target === "browser") {
      void webPlayer.start(t, startAt);
      return;
    }
    this.show(t);
    try {
      await api.castPlay(
        target,
        { provider: t.provider, url: t.url, data: t.data, startAt },
        cast.id,
      );
    } catch (e) {
      toasts.error(e);
    }
  }

  /** Opens the sheet for an episode without starting playback (e.g. from the now-playing bar). */
  show(t: Target) {
    this.purpose = "play";
    this.load(t);
    this.open = true;
  }

  /** Opens the sheet to pick the link that an episode or movie is downloaded from: Cloudstream's "download mirror". */
  chooseDownload(t: Target) {
    this.purpose = "download";
    this.load(t);
    this.open = true;
  }

  /**
   * The finished download the links ought to include (or "none"), when the ones here disagree with the download list;
   * null when they agree, or it is too early to tell.
   */
  private outdated(list: SourceList): string | null {
    // Reloading would empty the list the browser player falls back through.
    if (webPlayer.playing(list.provider, list.data) && webPlayer.current) return null;
    const d = downloads.find(list.provider, list.data);
    const saved = d?.status === "done" && !d.missing ? d : null;
    const listed = list.links.some((l) => l.source === DOWNLOADED_SOURCE);
    // The downloaded link comes first, so a list with other links and not that one won't get it.
    const stale = saved ? !listed && list.links.length > 0 : listed && (!!d || downloads.loaded);
    return stale ? (saved ? `${saved.id}:${saved.updated}` : "none") : null;
  }

  /** Shows an episode's links and subtitles in the sheet, resolved again if [fresh]. */
  load(t: Target, fresh = false) {
    this.target = t;
    const before = this.list;
    this.list = this.listFor(t, fresh);
    this.release(before);
  }

  /** An episode's list: the one the sheet or the browser player already has, loading it unless it's all there. */
  listFor(t: { provider: string; data: string }, fresh = false): SourceList {
    const have = [this.list, webPlayer.list].find((l) => l?.isFor(t));
    const list = have ?? new SourceList(t.provider, t.data);
    if (have && !fresh && (have.links.length || !have.done)) {
      const state = this.outdated(have);
      if (state === null || state === have.reloadedFor) return have;
      have.reloadedFor = state;
    } else list.reloadedFor = null;
    list.load(fresh);
    return list;
  }

  /** Stops loading a list that neither the sheet nor the browser player shows any more. */
  release(list: SourceList | null) {
    if (list && list !== this.list && list !== webPlayer.list) list.close();
  }

  /**
   * A link picked in the sheet, played on the chosen target. [currentlyPlaying]: the episode is the one on the
   * remote's device, so moving it elsewhere stops it there and carries on from the same point.
   */
  async pick(link: Link, currentlyPlaying: boolean) {
    const t = this.target;
    if (!t) return;
    const target = playTarget.effective;
    const remoteAt = player.state.position > 5 ? player.state.position : undefined;
    if (target === "browser") {
      this.hide();
      if (currentlyPlaying) {
        player.command("stop").catch(() => {});
        await webPlayer.start(t, remoteAt, link, [...this.chosenSubs]);
      } else if (webPlayer.playing(t.provider, t.data)) {
        webPlayer.addChosenSubs(this.chosenSubs);
        webPlayer.pick(link);
      } else await webPlayer.start(t, undefined, link, [...this.chosenSubs]);
      return;
    }
    try {
      if (currentlyPlaying && player.device === target) {
        await player.command("source", { linkId: link.id });
        return;
      }
      let startAt: number | undefined;
      if (webPlayer.playing(t.provider, t.data)) {
        startAt = webPlayer.position > 5 ? webPlayer.position : undefined;
        webPlayer.close();
      } else if (currentlyPlaying) {
        startAt = remoteAt;
        await player.command("stop").catch(() => {});
      }
      await api.castPlay(
        target,
        {
          provider: t.provider,
          url: t.url,
          data: t.data,
          linkId: link.id,
          subtitleIds: this.chosenSubs,
          startAt,
        },
        cast.id,
      );
    } catch (e) {
      toasts.error(e);
    }
  }

  hide() {
    this.open = false;
  }
}

export const sources = new Sources();
