<script module lang="ts">
  // Coming back from a title returns to the view that was left.
  let lastTab: "history" | "bookmarks" = "history";
</script>

<script lang="ts">
  import { api } from "#lib/api";
  import ConfirmDialog from "#lib/components/ConfirmDialog.svelte";
  import LoadError from "#lib/components/LoadError.svelte";
  import LoadingSkeleton from "#lib/components/LoadingSkeleton.svelte";
  import Poster from "#lib/components/Poster.svelte";
  import TileSkeleton from "#lib/components/TileSkeleton.svelte";
  import { episodeLine, timeLeft, watchedAgo, wideImages } from "#lib/history-format";
  import { entryKey, HistoryRemovals } from "#lib/history-removal.svelte";
  import { sources } from "#lib/sources.svelte";
  import { toasts } from "#lib/toast.svelte";
  import { BOOKMARK_LISTS, type HistoryEntry } from "#lib/types";
  import { Bookmark, History, Search, Trash2, X } from "@lucide/svelte";
  import { createQuery, useQueryClient } from "@tanstack/svelte-query";
  import { onDestroy, tick, untrack } from "svelte";

  let tab = $state(lastTab);
  $effect(() => {
    lastTab = tab;
  });
  let asking = $state(false);
  let clearing = $state(false);
  let historyGrid = $state<HTMLElement>();
  const client = useQueryClient();
  const history = createQuery(() => ({
    queryKey: ["history"],
    queryFn: api.history,
  }));
  const bookmarks = createQuery(() => ({
    queryKey: ["bookmarks"],
    queryFn: api.bookmarks,
  }));
  const activeQuery = $derived(tab === "history" ? history : bookmarks);

  const refreshHistory = () =>
    Promise.all([
      client.invalidateQueries({ queryKey: ["history"] }),
      client.invalidateQueries({ queryKey: ["continue"] }),
    ]);

  const removals = new HistoryRemovals<HistoryEntry>({
    toast: (entry, undo) =>
      toasts.show(
        "Removed from history",
        false,
        { label: "Undo", onclick: undo },
        { detail: entry.title },
      ),
    dismiss: (id) => toasts.dismiss(id),
    remove: async ({ provider, url }, unloading) => {
      // keepalive lets the request outlive the page.
      if (unloading)
        await fetch(`/api/history?${new URLSearchParams({ provider, url })}`, {
          method: "DELETE",
          keepalive: true,
        });
      else await api.deleteHistory(provider, url);
      await refreshHistory();
    },
    failed: toasts.error,
  });
  $effect(() => {
    const open = toasts.items.map((t) => t.id);
    untrack(() => removals.settle(open));
  });
  onDestroy(() => removals.flush());

  const watched = $derived((history.data ?? []).filter((h) => !removals.hides(h)));

  /** The time left, when it was watched and where. It wraps between these rather than inside one. */
  const historyNote = (h: HistoryEntry) =>
    [timeLeft(h.position, h.duration), watchedAgo(h.lastWatched), h.provider]
      .filter((part) => part != null)
      .map((part) => part.replaceAll(" ", "\u00a0"))
      .join("\u00a0· ");

  function play(h: HistoryEntry, data: string) {
    void sources.play({
      provider: h.provider,
      url: h.url,
      data,
      title: h.title,
      label: h.episodeLabel ?? null,
    });
  }

  async function forget(entry: HistoryEntry, index: number) {
    removals.add(entry);
    // The button that had focus is gone with its entry.
    await tick();
    const buttons = historyGrid?.querySelectorAll<HTMLButtonElement>(".forget");
    buttons?.[Math.min(index, buttons.length - 1)]?.focus({ preventScroll: true });
  }

  async function clearHistory() {
    clearing = true;
    try {
      await api.clearHistory();
      removals.discard();
      asking = false;
      await refreshHistory();
    } catch (error) {
      toasts.error(error);
    } finally {
      clearing = false;
    }
  }
</script>

<svelte:head><title>Library · Cloudstream</title></svelte:head>
<svelte:window onpagehide={() => removals.flush(true)} />

<div class="page">
  <div class="page-heading">
    <h1 class="page-title">Library</h1>
    <p>Your watchlist and the stories you’ve started.</p>
  </div>
  <div class="seg lit-edge" role="group" aria-label="Library view">
    <button
      aria-pressed={tab === "history"}
      class:on={tab === "history"}
      onclick={() => (tab = "history")}
      ><History size={17} strokeWidth={1.8} aria-hidden="true" /> History</button
    >
    <button
      aria-pressed={tab === "bookmarks"}
      class:on={tab === "bookmarks"}
      onclick={() => (tab = "bookmarks")}
      ><Bookmark size={17} strokeWidth={1.8} aria-hidden="true" /> Bookmarks</button
    >
  </div>

  {#if activeQuery.isPending}
    <LoadingSkeleton>
      {#if tab === "history"}
        <div class="history-actions"><span class="bone heading-bone"></span></div>
        <div class="history-grid placeholders">
          {#each Array(6) as _, i (i)}
            <div class="cell">
              <TileSkeleton horizontal row note />
              <span class="forget"></span>
            </div>
          {/each}
        </div>
      {:else}
        <div class="section-title title-space"><span class="bone heading-bone"></span></div>
        <div class="poster-grid bookmark-grid">
          {#each Array(12) as _, i (i)}
            <TileSkeleton />
          {/each}
        </div>
      {/if}
    </LoadingSkeleton>
  {:else if activeQuery.isError}
    <LoadError
      block
      title={`Couldn’t load your ${tab}`}
      message={activeQuery.error.message}
      onretry={() => activeQuery.refetch()}
    />
  {:else if tab === "history"}
    {#if watched.length}
      <div class="history-actions">
        <h2 class="section-title">Recently watched <span class="muted">{watched.length}</span></h2>
        <button class="clear-trigger" onclick={() => (asking = true)} disabled={clearing}>
          <Trash2 size={16} strokeWidth={1.8} aria-hidden="true" /> Clear all
        </button>
      </div>
      <div class="history-grid" bind:this={historyGrid}>
        {#each watched as h, i (entryKey(h))}
          {@const episode = episodeLine(h.episodeLabel)}
          {@const data = h.episodeData}
          <div class="cell">
            <Poster
              provider={h.provider}
              url={h.url}
              name={h.title}
              poster={wideImages(h)}
              badge={false}
              lead={episode.number ?? ""}
              meta={episode.name ?? ""}
              note={historyNote(h)}
              progress={h.duration ? (h.position ?? 0) / h.duration : null}
              horizontal
              row
              onplay={data ? () => play(h, data) : undefined}
            />
            <button
              class="forget"
              onclick={() => forget(h, i)}
              aria-label="Remove {h.title} from history"
              ><X size={16} strokeWidth={1.8} aria-hidden="true" /></button
            >
          </div>
        {/each}
      </div>
    {:else}
      <div class="empty library-empty">
        <History size={32} strokeWidth={1.8} aria-hidden="true" />
        <h2>Your story starts here</h2>
        <p>Titles you watch will appear here, so you can pick up where you left off.</p>
        <a class="btn" href="/"><Search size={17} aria-hidden="true" /> Find something to watch</a>
      </div>
    {/if}
  {:else if bookmarks.data?.length}
    {#each BOOKMARK_LISTS as list (list)}
      {@const items = bookmarks.data.filter((b) => b.list === list)}
      {#if items.length}
        <h2 class="section-title">
          {list[0].toUpperCase() + list.slice(1)}
          <span class="muted">{items.length}</span>
        </h2>
        <div class="poster-grid bookmark-grid">
          {#each items as b (b.provider + b.url)}
            <Poster
              provider={b.provider}
              url={b.url}
              name={b.title}
              poster={b.poster}
              badge={false}
              showProvider
            />
          {/each}
        </div>
      {/if}
    {/each}
  {:else if bookmarks.isSuccess}
    <div class="empty library-empty">
      <Bookmark size={32} strokeWidth={1.8} aria-hidden="true" />
      <h2>Keep your next watch close</h2>
      <p>Choose “Add to library” on a title to save it here.</p>
      <a class="btn" href="/">Browse titles</a>
    </div>
  {/if}
</div>

{#if asking}
  <ConfirmDialog
    title="Clear watch history?"
    confirm="Clear history"
    busyLabel="Clearing…"
    busy={clearing}
    onconfirm={clearHistory}
    oncancel={() => (asking = false)}
  >
    <p>
      This removes all titles from your history and deletes their saved watch progress. Your
      bookmarks will stay in your library.
    </p>
  </ConfirmDialog>
{/if}

<style>
  .seg {
    display: inline-flex;
    position: relative;
    background: rgb(255 255 255 / 0.08);
    border-radius: var(--radius-full);
    padding: 3px;
    margin-bottom: 8px;
  }
  .seg button {
    position: relative;
    display: inline-flex;
    align-items: center;
    gap: 8px;
    min-height: 34px;
    padding: 4px 16px;
    border-radius: var(--radius-full);
    font-weight: 600;
    color: var(--muted);
  }
  .seg button:hover:not(.on) {
    color: var(--text);
  }
  /* Slimmer than a finger, whose target reaches past it. */
  .seg button::after {
    content: "";
    position: absolute;
    inset: -5px 0;
  }
  .seg button.on {
    background: rgb(255 255 255 / 0.14);
    color: var(--text);
  }
  .bookmark-grid {
    margin-top: 12px;
  }
  .history-grid {
    display: grid;
    grid-template-columns: repeat(auto-fill, minmax(min(100%, 240px), 1fr));
    gap: 24px 16px;
    margin-top: 12px;
    --card-w-h: 100%;
  }
  /* As tall as the headings these stand for. */
  .title-space {
    height: 1.2em;
  }
  .heading-bone {
    display: block;
    width: 180px;
    height: 100%;
    border-radius: var(--radius-sm);
  }
  .history-actions .heading-bone {
    height: 22px;
  }
  .placeholders .forget {
    visibility: hidden;
  }
  .library-empty {
    max-width: 440px;
    margin: 24px auto 0;
  }
  .library-empty h2 {
    margin-top: 16px;
    color: var(--text);
    font-size: var(--fs-title-lg);
  }
  .library-empty p {
    margin: 10px 0 20px;
    font-size: var(--fs-body);
    overflow-wrap: anywhere;
  }
  .history-actions {
    display: flex;
    flex-wrap: wrap;
    align-items: center;
    justify-content: space-between;
    gap: 0 16px;
    min-height: 44px;
    margin: 24px 0 12px;
  }
  .history-actions h2 {
    margin: 0;
  }
  .clear-trigger {
    display: inline-flex;
    align-items: center;
    justify-content: center;
    gap: 8px;
    min-height: 44px;
    /* Stays against the right edge when it wraps on the narrowest phones. */
    margin: 0 -12px 0 auto;
    padding: 0 12px;
    border-radius: var(--radius-control);
    color: var(--muted);
    font-size: var(--fs-body);
    font-weight: 600;
    white-space: nowrap;
  }
  .clear-trigger:hover {
    background: var(--surface-2);
    color: var(--text);
  }
  .cell {
    position: relative;
    min-width: 0;
  }
  .forget {
    position: absolute;
    top: 6px;
    right: 6px;
    width: 44px;
    height: 44px;
    display: grid;
    place-items: center;
    border-radius: 50%;
    background: rgb(0 0 0 / 0.6);
    opacity: 0.85;
  }
  .forget:hover {
    opacity: 1;
    background: rgb(0 0 0 / 0.85);
  }
  /* Phones list history as compact rows; the remove button sits beside the text, not on the artwork. */
  @media (max-width: 599px) {
    .history-grid {
      grid-template-columns: minmax(0, 1fr);
      gap: 14px;
      margin-top: 0;
    }
    .history-grid .cell {
      display: flex;
      align-items: center;
      gap: 4px;
    }
    .history-grid .cell :global(.tile) {
      flex: 1;
      min-width: 0;
    }
    .forget {
      position: static;
      flex: 0 0 44px;
      margin-right: -10px;
      background: none;
      color: var(--muted);
    }
    .forget:hover {
      background: var(--surface-2);
      color: var(--text);
    }
  }
</style>
