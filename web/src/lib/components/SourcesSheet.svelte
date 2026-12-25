<script lang="ts">
  import { Captions, Check, Download, RefreshCw, TriangleAlert, X } from "@lucide/svelte";
  import { createQuery } from "@tanstack/svelte-query";
  import { untrack } from "svelte";
  import { api } from "../api";
  import { modal } from "../dialog";
  import { count, recordText, streamType } from "../link-text";
  import { playTarget } from "../play-target.svelte";
  import { player } from "../player.svelte";
  import { orderSubtitles } from "../player/rules";
  import { SERVER_AWAY } from "../reconnect";
  import {
    AUTO_QUALITY,
    DOWNLOADED_SOURCE,
    compareLinks,
    groupLinks,
    linkPriority,
    linkVisible,
  } from "../ranking";
  import { downloads } from "../downloads.svelte";
  import { sources } from "../sources.svelte";
  import { webPlayer } from "../web-player.svelte";
  import ConfirmDialog from "./ConfirmDialog.svelte";
  import SourceProfiles from "./SourceProfiles.svelte";

  const settings = createQuery(() => ({
    queryKey: ["settings"],
    queryFn: api.settings,
    enabled: sources.open,
    refetchInterval: sources.open ? 3000 : false,
  }));
  const profile = $derived(
    settings.data?.source_profiles.find((p) => p.id === settings.data?.source_profile),
  );

  const t = $derived(sources.target);
  /** Playing in this browser's player, or in the server's mpv. */
  const inBrowser = $derived(!!t && webPlayer.playing(t.provider, t.data));
  const playingThis = $derived(
    !!t && player.state.provider === t.provider && player.state.data === t.data,
  );
  const activeLink = $derived(
    inBrowser ? webPlayer.current : playingThis ? player.state.link : null,
  );
  const currentLink = $derived(activeLink?.id);
  const subtitles = $derived(orderSubtitles(sources.subtitles, activeLink, true));
  const failed = $derived(
    new Set(inBrowser ? webPlayer.failed : playingThis ? (player.state.failedLinks ?? []) : []),
  );
  const statusMessage = $derived(
    inBrowser
      ? webPlayer.status === "resolving" && !sources.list?.away
        ? webPlayer.message
        : null
      : playingThis && player.state.status === "resolving"
        ? player.state.message
        : null,
  );
  // What auto-play would pick next: the best link that hasn't failed.
  const ranked = $derived([...sources.links].sort((a, b) => compareLinks(a, b, profile)));
  const visible = $derived(ranked.filter((l) => linkVisible(l, profile, failed, currentLink)));
  const groups = $derived(groupLinks(visible));
  const best = $derived(visible.find((l) => l.playable && !failed.has(l.id))?.id);
  let subsOpen = $state(false);
  // A live stream has no end to download. A target that didn't bring its details has them asked for here.
  const details = createQuery(() => ({
    queryKey: ["details", t?.provider, t?.url],
    queryFn: () => api.details(t!.provider, t!.url),
    enabled: sources.open && !!t && !t.details && downloads.available,
  }));
  const kind = $derived(t?.details?.kind ?? details.data?.kind);
  // Offered when the details can't be had too: the server refuses a live one anyway.
  const canDownload = $derived(kind ? kind !== "live" : details.isError);
  // Cloudstream's "download mirror": these links can be downloaded on the server (plain files and HLS, no DRM).
  $effect(() => (sources.open ? untrack(() => downloads.useWhileVisible()) : undefined));
  /** The download waiting for a yes to replace the file that's already there. */
  let replacing = $state<{ target: NonNullable<typeof sources.target>; linkId: string } | null>(
    null,
  );
  const item = $derived(t ? `${t.provider}\n${t.data}` : "");
  /** How starting a download went. Shown in the sheet, since a toast is dimmed and out of reach behind it. */
  let note = $state<{ text: string; failed: boolean } | null>(null);
  // Both are about this item, and the sheet moves on with what is playing.
  $effect(() => {
    void item;
    void sources.open;
    note = null;
    replacing = null;
  });
  function start(t: NonNullable<typeof sources.target>, linkId: string, replace = false) {
    const from = item;
    // Emptied first, so the same answer twice is announced twice.
    note = null;
    void downloads.start(t, linkId, replace, (text, failed) => {
      if (from === item) note = { text, failed };
    });
  }
  /** Downloads one link; when the item is already downloaded, replaces the file only after asking. */
  function downloadLink(t: NonNullable<typeof sources.target>, linkId: string) {
    if (downloads.isStarting(t.provider, t.data)) return;
    const d = downloads.find(t.provider, t.data);
    if (d?.status === "done" && !d.missing) replacing = { target: t, linkId };
    else start(t, linkId);
  }
  function replaceFile() {
    const r = replacing;
    replacing = null;
    if (r) start(r.target, r.linkId, true);
  }
  const downloadable = (l: (typeof sources.links)[number]) =>
    l.playable &&
    !l.drm &&
    l.source !== DOWNLOADED_SOURCE &&
    (l.type === "VIDEO" || l.type === "M3U8");

  // Follow the remote player (mpv or a cast device) while the sheet is open: when it moves on to another episode
  // (next/previous, auto-advance, played from elsewhere) show that episode's links. The browser player reloads
  // them itself on start. Only changes count, so opening the sheet for an episode that isn't playing keeps it; that
  // takes knowing what was playing before it opened.
  let followed: string | null = null;
  $effect(() => {
    const s = player.state;
    const key = s.provider && s.data ? `${s.provider}\n${s.data}` : null;
    if (key === followed) return;
    followed = key;
    if (!untrack(() => sources.open) || !s.provider || !s.url || !s.data) return;
    if (untrack(() => webPlayer.playing(s.provider!, s.data!))) return;
    untrack(() =>
      sources.load({
        provider: s.provider!,
        url: s.url!,
        data: s.data!,
        title: s.title ?? "",
        label: s.episodeLabel ?? null,
      }),
    );
  });

  function toggleSub(id: string) {
    sources.chosenSubs = sources.chosenSubs.includes(id)
      ? sources.chosenSubs.filter((s) => s !== id)
      : [...sources.chosenSubs, id];
    if (!sources.chosenSubs.includes(id)) return;
    const sub = sources.subtitles.find((s) => s.id === id);
    if (inBrowser && sub) void webPlayer.selectSubtitle(sub);
    else if (playingThis) player.command("sub-add", { id });
  }
</script>

{#if sources.open && t}
  <dialog
    class="sheet"
    aria-label="Sources"
    {@attach modal}
    oncancel={() => sources.hide()}
    onclick={(event) => {
      if (event.target !== event.currentTarget) return;
      const bounds = event.currentTarget.getBoundingClientRect();
      if (
        event.clientX < bounds.left ||
        event.clientX > bounds.right ||
        event.clientY < bounds.top ||
        event.clientY > bounds.bottom
      )
        sources.hide();
    }}
  >
    <div class="grab"></div>
    <header>
      <div class="head-text">
        <h2>Sources</h2>
        <div class="muted ellipsis">
          {t.title}{t.label ? ` · ${t.label}` : ""}
          {playTarget.remote ? ` · on ${playTarget.label}` : ""}
        </div>
      </div>
      <button
        class="close"
        onclick={() => sources.load(t, true)}
        disabled={!sources.done}
        aria-label="Reload links"
        title="Reload links"
        ><RefreshCw
          size={20}
          strokeWidth={1.8}
          class={{ spin: !sources.done }}
          aria-hidden="true"
        /></button
      >
      <button class="close" onclick={() => sources.hide()} aria-label="Close"
        ><X size={22} strokeWidth={1.8} aria-hidden="true" /></button
      >
    </header>
    <p class={["note", { err: note?.failed }]} role="status">{note?.text}</p>
    <div class="list">
      <div class="profile-controls">
        {#if settings.data}
          <SourceProfiles
            settings={settings.data}
            knownSources={sources.links.map((l) => l.source)}
            showPreview={false}
          />
        {:else if settings.isError}
          <p class="err">
            Could not load source profiles. <button class="btn" onclick={() => settings.refetch()}
              >Retry</button
            >
          </p>
        {:else}<p class="muted">Loading source profiles…</p>{/if}
      </div>
      <div class="status">
        {#if !sources.done}
          <div class="spinner"></div>
          <span
            >{sources.list?.away
              ? SERVER_AWAY
              : `Finding links… ${sources.links.length} so far`}</span
          >
        {:else if sources.error && !sources.links.length}
          <TriangleAlert size={18} strokeWidth={1.8} aria-hidden="true" /><span class="err"
            >{sources.error}</span
          >
        {:else}
          <span>{count(visible.length, "link")} from {count(groups.length, "source")}</span>
        {/if}
        {#if visible.length < sources.links.length}<span
            >{sources.links.length - visible.length} hidden by profile</span
          >{/if}
        {#if statusMessage}
          <span class="accent">· {statusMessage}</span>
        {/if}
      </div>

      {#if sources.done && sources.links.length && !visible.length}
        <p class="empty">
          This profile hides every link. Choose another profile or edit its visibility settings.
        </p>
      {/if}
      {#each groups as g (g.source)}
        <div class="group">
          <div class="group-name">
            <span>{g.source}</span>
            <span class={["record", { good: g.links[0].score > 0.6, poor: g.links[0].score < 0.4 }]}
              >{recordText(g.links[0])}</span
            >
          </div>
          {#each g.links as l (l.id)}
            {@const detailAt = l.name.indexOf(" · ")}
            <div class="link-row">
              <button
                class={[
                  "link",
                  {
                    current: l.id === currentLink,
                    failed: failed.has(l.id) && l.id !== currentLink,
                  },
                ]}
                disabled={!l.playable}
                onclick={() => sources.pick(l, playingThis)}
              >
                <span class="lname">
                  <span class="row-top">
                    <span class={["q", { hd: l.quality >= 720 && l.quality !== AUTO_QUALITY }]}
                      >{l.qualityLabel}</span
                    >
                    <span class="type">{streamType(l.type)}</span>
                    {#if failed.has(l.id) && l.id !== currentLink}
                      <span class="tag bad">Failed</span>
                    {:else if l.id === currentLink}
                      <span class="tag selected"
                        ><Check size={14} strokeWidth={2} aria-hidden="true" /> Playing</span
                      >
                    {:else if l.id === best}
                      <span class="tag">Best</span>
                    {/if}
                  </span>
                  <span class="link-name"
                    >{detailAt === -1 ? l.name : l.name.slice(0, detailAt)}</span
                  >
                  {#if detailAt !== -1}
                    <span class="details">{l.name.slice(detailAt + 3)}</span>
                  {/if}
                  <span class="host"
                    >{l.host}{l.proxied ? " · proxied" : ""}{l.drm
                      ? l.playable
                        ? " · ClearKey"
                        : " · DRM (unsupported)"
                      : ""} · priority {linkPriority(l, profile)}</span
                  >
                </span>
              </button>
              {#if t && downloads.available && canDownload && downloadable(l)}
                <button
                  class="link-download"
                  onclick={() => downloadLink(t, l.id)}
                  aria-busy={downloads.isStarting(t.provider, t.data)}
                  aria-label="Download this link on the server: {l.source} {l.qualityLabel}"
                  title="Download this link on the server"
                >
                  <Download size={18} strokeWidth={1.8} aria-hidden="true" />
                </button>
              {/if}
            </div>
          {/each}
        </div>
      {/each}
    </div>

    {#if sources.subtitles.length}
      <div class="subs">
        <button class="subs-head" onclick={() => (subsOpen = !subsOpen)}>
          <Captions size={18} strokeWidth={1.8} aria-hidden="true" />
          <span>Subtitles ({sources.subtitles.length})</span>
          <span class="muted"
            >{sources.chosenSubs.length
              ? `${sources.chosenSubs.length} chosen`
              : "English added automatically"}</span
          >
        </button>
        {#if subsOpen}
          <div class="sub-list">
            {#each subtitles as s (s.id)}
              <button
                class={["chip", { on: sources.chosenSubs.includes(s.id) }]}
                onclick={() => toggleSub(s.id)}>{s.lang}</button
              >
            {/each}
          </div>
        {/if}
      </div>
    {/if}
  </dialog>

  {#if replacing}
    <ConfirmDialog
      title="Replace the downloaded file?"
      confirm="Replace file"
      onconfirm={replaceFile}
      oncancel={() => (replacing = null)}
    >
      <p>The current file is deleted before this source starts downloading.</p>
    </ConfirmDialog>
  {/if}
{/if}

<style>
  .sheet::backdrop {
    background: var(--overlay);
    animation: scrim-in 200ms ease-out both;
  }
  .sheet {
    position: fixed;
    left: 0;
    right: 0;
    bottom: 0;
    top: auto;
    width: 100%;
    max-width: none;
    margin: 0;
    padding: 0;
    color: var(--text);
    max-height: 86dvh;
    z-index: 61;
    background: var(--surface);
    border: 0;
    border-top: 1px solid var(--line);
    border-radius: var(--radius-lg) var(--radius-lg) 0 0;
    display: flex;
    flex-direction: column;
    padding-bottom: var(--safe-b);
    animation: up 300ms cubic-bezier(0.16, 1, 0.3, 1) both;
  }
  @keyframes scrim-in {
    from {
      opacity: 0;
    }
  }
  @keyframes up {
    from {
      transform: translateY(30px);
      opacity: 0;
    }
  }
  .grab {
    width: 40px;
    height: 4px;
    border-radius: 2px;
    background: var(--surface-3);
    margin: 8px auto 0;
  }
  header {
    display: flex;
    align-items: flex-start;
    gap: 12px;
    padding: 10px 16px 6px;
  }
  .head-text {
    flex: 1;
    min-width: 0;
  }
  h2 {
    font-size: var(--fs-title);
  }
  .close {
    width: 44px;
    height: 44px;
    flex-shrink: 0;
    display: grid;
    place-items: center;
    border-radius: 50%;
    transition:
      background-color 150ms ease,
      transform 150ms ease;
  }
  .close:hover:not(:disabled) {
    background: var(--surface-2);
  }
  .close:disabled {
    opacity: 0.5;
    cursor: default;
  }
  .close :global(.spin) {
    animation: spin 1s linear infinite;
  }
  @keyframes spin {
    to {
      transform: rotate(360deg);
    }
  }
  .close:active {
    transform: scale(0.92);
  }
  .ellipsis {
    white-space: nowrap;
    overflow: hidden;
    text-overflow: ellipsis;
  }
  .status {
    display: flex;
    align-items: center;
    gap: 8px;
    padding: 4px 16px 10px;
    font-size: var(--fs-body);
    color: var(--muted);
    flex-wrap: wrap;
  }
  .err {
    color: var(--danger);
  }
  .note {
    margin: 0;
    padding: 4px 16px;
    font-size: var(--fs-body);
    overflow-wrap: anywhere;
  }
  .note:empty {
    padding: 0;
  }
  .accent {
    color: var(--accent);
  }
  .list {
    overflow-y: auto;
    padding: 0 8px 8px;
    flex: 1;
  }
  .profile-controls {
    padding: 10px 8px 12px;
  }
  .empty {
    padding: 12px 8px;
    color: var(--muted);
  }
  .group-name {
    display: flex;
    align-items: baseline;
    justify-content: space-between;
    gap: 8px;
    font-size: var(--fs-body-sm);
    font-weight: 600;
    color: var(--muted);
    padding: 20px 8px 8px;
  }
  .record {
    font-weight: 500;
    font-size: var(--fs-sm);
  }
  .record.good {
    color: var(--good);
  }
  .record.poor {
    color: var(--danger);
  }
  .tag {
    display: inline-flex;
    align-items: center;
    gap: 4px;
    flex-shrink: 0;
    font-size: var(--fs-xs);
    font-weight: 700;
    padding: 2px 7px;
    border-radius: var(--radius-full);
    background: var(--accent-soft);
    color: var(--accent);
  }
  .tag.selected {
    margin-left: auto;
  }
  .tag.bad {
    background: transparent;
    color: var(--danger);
    border: 1px solid currentColor;
  }
  .link.failed .lname {
    opacity: 0.6;
  }
  .link-row {
    display: flex;
    gap: 4px;
    margin-bottom: 4px;
  }
  .link-row .link {
    margin-bottom: 0;
  }
  .link-download {
    flex-shrink: 0;
    display: grid;
    place-items: center;
    width: 44px;
    border-radius: var(--radius-control);
    background: var(--surface-2);
    color: var(--muted);
    transition:
      background-color 150ms ease,
      color 150ms ease;
  }
  .link-download:hover {
    background: var(--surface-3);
    color: var(--text);
  }
  .link {
    width: 100%;
    display: block;
    padding: 12px;
    margin-bottom: 4px;
    border-radius: var(--radius-sm);
    text-align: left;
    min-height: 52px;
    background: var(--surface-2);
    transition:
      background-color 150ms ease,
      color 150ms ease;
  }
  .link:hover:not(:disabled) {
    background: var(--surface-3);
  }
  .link.current {
    background: var(--accent-soft);
    color: var(--text);
  }
  .link:disabled {
    opacity: 0.4;
    cursor: default;
  }
  .q {
    flex-shrink: 0;
    min-width: 46px;
    text-align: center;
    font-size: var(--fs-body-sm);
    font-weight: 700;
    padding: 3px 6px;
    border-radius: var(--radius-sm);
    background: var(--surface-3);
    color: var(--muted);
  }
  .q.hd {
    background: var(--accent-soft);
    color: var(--accent);
  }
  .lname {
    flex: 1;
    min-width: 0;
    display: flex;
    flex-direction: column;
    gap: 3px;
  }
  .row-top {
    display: flex;
    align-items: center;
    gap: 8px;
    margin-bottom: 4px;
  }
  .row-top .tag:last-child {
    margin-left: auto;
  }
  .link-name {
    font-weight: 600;
    line-height: 1.35;
  }
  .link-name,
  .details {
    overflow-wrap: anywhere;
  }
  .details {
    font-size: var(--fs-body-sm);
    color: var(--muted);
  }
  .host {
    font-size: var(--fs-sm);
    color: var(--faint);
    overflow-wrap: anywhere;
  }
  .type {
    flex-shrink: 0;
    font-size: var(--fs-sm);
    color: var(--muted);
  }
  .link :global(svg) {
    flex-shrink: 0;
  }
  .subs {
    border-top: 1px solid var(--line);
    padding: 6px 16px 12px;
  }
  .subs-head {
    display: flex;
    align-items: center;
    gap: 8px;
    width: 100%;
    min-height: 44px;
    padding: 8px 0;
    font-weight: 600;
  }
  .subs-head .muted {
    margin-left: auto;
    font-weight: 400;
    font-size: var(--fs-body-sm);
  }
  .sub-list {
    display: flex;
    flex-wrap: wrap;
    gap: 6px;
    max-height: 160px;
    overflow-y: auto;
  }
  @media (min-width: 900px) {
    .sheet {
      left: auto;
      right: 16px;
      bottom: 16px;
      top: 16px;
      width: 440px;
      height: calc(100dvh - 32px);
      max-height: none;
      border-radius: var(--radius-lg);
      border: 1px solid var(--line);
      animation-name: side-in;
    }
    .grab {
      display: none;
    }
  }
  @keyframes side-in {
    from {
      opacity: 0;
      transform: translateX(30px);
    }
  }
  @media (prefers-reduced-motion: reduce) {
    .sheet,
    .sheet::backdrop {
      animation: none;
    }
    .close:active {
      transform: none;
    }
    .close :global(.spin) {
      animation: none;
    }
  }
</style>
