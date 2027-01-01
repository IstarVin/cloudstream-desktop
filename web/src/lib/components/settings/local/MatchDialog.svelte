<script lang="ts">
  import { api } from "#lib/api";
  import SearchField from "#lib/components/SearchField.svelte";
  import { modal } from "#lib/dialog";
  import type { LocalLibrary, LocalTitle } from "#lib/types";
  import { Check, Film } from "@lucide/svelte";
  import { createQuery } from "@tanstack/svelte-query";

  // Picks which of TMDB's entries a title of the library is.
  let {
    title,
    onpicked,
    onclose,
  }: {
    title: LocalTitle;
    onpicked: (library: LocalLibrary) => void;
    onclose: () => void;
  } = $props();

  const id = $props.id();
  let text = $state("");
  let query = $state("");
  let working = $state<number | "none" | "again" | null>(null);
  let error = $state("");

  const matches = createQuery(() => ({
    queryKey: ["local-matches", title.id, query],
    queryFn: ({ signal }) => api.localMatches(title.id, query, signal),
    retry: false,
  }));
  const problem = $derived(error || (matches.error ? matches.error.message : ""));

  async function pick(what: number | "none" | "again") {
    if (working !== null) return;
    working = what;
    error = "";
    try {
      onpicked(
        what === "again"
          ? await api.matchLocalAgain(title.id)
          : await api.pickLocalMatch(title.id, what === "none" ? null : what),
      );
    } catch (e) {
      error = e instanceof Error ? e.message : "Couldn't save that. Try again.";
    } finally {
      working = null;
    }
  }
</script>

<dialog
  class="dialog"
  {@attach modal}
  aria-labelledby="{id}-title"
  aria-describedby="{id}-file"
  oncancel={(e) => {
    e.preventDefault();
    onclose();
  }}
  onclick={(e) => {
    if (e.target === e.currentTarget) onclose();
  }}
>
  <div class="dialog-content">
    <h2 class="dialog-title" id="{id}-title">
      Which {title.show ? "show" : "movie"} is “{title.name}”?
    </h2>
    <p class="file" id="{id}-file">{title.file}</p>
    <SearchField
      bind:value={text}
      label="Search TMDB"
      placeholder="Name, TMDB link or IMDb id"
      onsubmit={(e) => {
        e.preventDefault();
        query = text.trim();
      }}
      onempty={() => (query = "")}
    />
    <div class="dialog-body results" aria-busy={matches.isFetching}>
      {#if problem}<p class="error" role="alert">{problem}</p>{/if}
      {#each matches.data ?? [] as m (m.tmdbId)}
        {@const current = m.tmdbId === title.found?.tmdbId}
        <button
          class={["match", { current }]}
          aria-pressed={current}
          disabled={working !== null}
          onclick={() => pick(m.tmdbId)}
        >
          <span class="poster">
            <Film size={18} strokeWidth={1.8} aria-hidden="true" />
            {#if m.poster}<img
                src={m.poster}
                alt=""
                loading="lazy"
                referrerpolicy="no-referrer"
                onerror={(e) => e.currentTarget.setAttribute("hidden", "")}
              />{/if}
          </span>
          <span class="words">
            <span class="name"
              >{m.name}{#if m.year}<span class="year">{m.year}</span>{/if}</span
            >
            {#if m.plot}<span class="plot">{m.plot}</span>{/if}
          </span>
          {#if working === m.tmdbId}<span class="spinner"></span>
          {:else if current}<Check size={18} strokeWidth={2} aria-hidden="true" />{/if}
        </button>
      {:else}
        {#if matches.isPending}<p class="empty" role="status">Searching…</p>
        {:else if !problem}<p class="empty" role="status">
            TMDB has nothing under that name. Try another spelling, or paste a link from
            themoviedb.org.
          </p>{/if}
      {/each}
    </div>
    <div class="dialog-actions">
      {#if title.match === "picked" || title.match === "none"}
        <button class="btn" disabled={working !== null} onclick={() => pick("again")}
          >Match by name</button
        >
      {/if}
      {#if title.match !== "none"}
        <button class="btn" disabled={working !== null} onclick={() => pick("none")}
          >Not on TMDB</button
        >
      {/if}
      <button class="btn" onclick={onclose}>Cancel</button>
    </div>
  </div>
</dialog>

<style>
  .dialog {
    width: min(560px, calc(100% - 32px));
  }
  .file {
    margin: 4px 0 14px;
    color: var(--muted);
    font-size: var(--fs-body-sm);
    overflow-wrap: anywhere;
  }
  .results {
    /* The same height for every search, so the buttons below stay where they are. */
    height: 400px;
    margin-top: 10px;
  }
  .match {
    display: flex;
    align-items: center;
    gap: 14px;
    width: 100%;
    padding: 8px;
    border-radius: var(--radius-control);
    color: var(--text);
    text-align: left;
  }
  .match:hover:not(:disabled) {
    background: var(--surface-2);
  }
  .match.current {
    background: var(--accent-soft);
  }
  .match:focus-visible {
    outline-offset: -2px;
  }
  .poster {
    position: relative;
    display: grid;
    flex: none;
    place-items: center;
    width: 52px;
    aspect-ratio: 2 / 3;
    overflow: hidden;
    border-radius: 8px;
    background: var(--surface-3);
    color: var(--muted);
  }
  .poster img {
    position: absolute;
    inset: 0;
    width: 100%;
    height: 100%;
    object-fit: cover;
  }
  .words {
    display: grid;
    flex: 1;
    gap: 2px;
    min-width: 0;
  }
  .name {
    font-weight: 500;
    overflow-wrap: anywhere;
  }
  .year {
    margin-left: 8px;
    color: var(--muted);
    font-weight: 400;
  }
  .plot {
    display: -webkit-box;
    overflow: hidden;
    color: var(--muted);
    font-size: var(--fs-body-sm);
    line-height: 18px;
    -webkit-box-orient: vertical;
    -webkit-line-clamp: 2;
    line-clamp: 2;
  }
  .empty {
    padding: 12px 8px;
  }
  .error {
    padding: 4px 8px 12px;
    color: var(--danger);
  }
  .spinner {
    width: 16px;
    height: 16px;
  }
</style>
