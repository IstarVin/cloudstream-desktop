<script lang="ts">
  import ConfirmDialog from "#lib/components/ConfirmDialog.svelte";
  import LoadError from "#lib/components/LoadError.svelte";
  import Poster from "#lib/components/Poster.svelte";
  import SearchField from "#lib/components/SearchField.svelte";
  import { recentSearches } from "#lib/recent-searches.svelte";
  import { searchState } from "#lib/search-state.svelte";
  import { typeLabel } from "#lib/type-label";
  import type { SearchItem } from "#lib/types";
  import { goto } from "$app/navigation";
  import { page } from "$app/state";
  import {
    Film,
    History,
    LayoutGrid,
    Radio,
    RefreshCw,
    Search,
    Sparkles,
    Tv,
    X,
  } from "@lucide/svelte";
  import { tick, untrack } from "svelte";
  import { MediaQuery } from "svelte/reactivity";

  const st = searchState;
  const provider = $derived(page.url.searchParams.get("provider") || "");
  // The URL holds the submitted query; the input keeps its own draft across navigation.
  const urlQuery = () => page.url.searchParams.get("q") ?? "";

  const TYPE_GROUPS = {
    Movies: { icon: Film, types: ["Movie", "AnimeMovie"] },
    Series: { icon: Tv, types: ["TvSeries", "AsianDrama", "Cartoon", "Documentary"] },
    Anime: { icon: Sparkles, types: ["Anime", "OVA", "AnimeMovie"] },
    Live: { icon: Radio, types: ["Live"] },
  };
  const matches = (i: SearchItem) =>
    !st.type || TYPE_GROUPS[st.type as keyof typeof TYPE_GROUPS].types.includes(i.type ?? "");
  const visible = $derived(
    st.results.map((r) => ({ ...r, items: r.items.filter(matches) })).filter((r) => r.items.length),
  );
  const resultCount = $derived(visible.reduce((total, group) => total + group.items.length, 0));
  const submittedQuery = $derived(urlQuery().trim());
  const filtered = $derived(!!st.type && !!st.results.length);
  const unfinished = $derived(!st.answered.length || st.lost);
  const again = () => st.run(submittedQuery, provider, true);

  // Two rows of each provider's matches until asked for the rest.
  const phone = new MediaQuery("max-width: 599px");
  const limit = $derived(phone.current ? 6 : 12);

  async function toggle(name: string, button: HTMLElement) {
    if (!st.expanded.includes(name)) {
      st.expanded.push(name);
      return;
    }
    st.expanded = st.expanded.filter((p) => p !== name);
    // The list above the button just shrank; stay with it.
    await tick();
    button.scrollIntoView({ block: "nearest" });
  }

  recentSearches.reload();
  let root: HTMLElement;

  function search(query: string) {
    const q = query.trim();
    st.draft = q;
    recentSearches.add(q);
    if (urlQuery() === q) st.run(q, provider, true);
    else {
      const params = new URLSearchParams();
      if (provider) params.set("provider", provider);
      if (q) params.set("q", q);
      goto(`/search?${params}`, { replace: true });
    }
  }

  function submit(e: SubmitEvent) {
    e.preventDefault();
    search(st.draft);
  }

  const focusField = () => root.querySelector<HTMLInputElement>('input[type="search"]')?.focus();

  // What was pressed goes with its entry, so a keyboard needs somewhere to be. A click or tap (`detail` above 0)
  // is left alone: focusing the field would bring up a phone's keyboard.
  function searchAgain(e: MouseEvent, query: string) {
    if (e.detail === 0) focusField();
    search(query);
  }

  async function forget(e: MouseEvent, query: string, index: number) {
    recentSearches.remove(query);
    if (e.detail !== 0) return;
    await tick();
    const rest = root.querySelectorAll<HTMLButtonElement>(".recent .remove");
    if (rest.length) rest[Math.min(index, rest.length - 1)].focus();
    else focusField();
  }

  // Open while asking about clearing them all, noting whether a keyboard asked.
  let clearing = $state<{ keyboard: boolean }>();

  async function clearRecent() {
    const keyboard = clearing?.keyboard;
    clearing = undefined;
    recentSearches.clear();
    if (!keyboard) return;
    // The field can't take focus until the dialog is gone.
    await tick();
    focusField();
  }

  /** Emptying the box starts over instead of leaving the last results under it. */
  function emptied() {
    if (urlQuery())
      goto(provider ? `/search?${new URLSearchParams({ provider })}` : "/search", {
        replace: true,
        reset: false,
      });
  }

  $effect(() => {
    const q = urlQuery();
    const source = provider;
    untrack(() => {
      if (st.run(q, source)) st.draft = q;
    });
  });
</script>

<div class="page" bind:this={root}>
  <div class="page-heading">
    <h1 class="page-title">Search</h1>
    <p>
      {provider ? `Find a title on ${provider}.` : "Find a title across your providers."}
    </p>
  </div>
  <SearchField
    large
    bind:value={st.draft}
    label="Search"
    placeholder={provider ? `Search ${provider}` : "Search every provider"}
    onsubmit={submit}
    onempty={emptied}
  />

  {#if provider}
    <div class="search-scope">
      <span>Searching in <strong>{provider}</strong></span>
      <a href={`/search${submittedQuery ? `?${new URLSearchParams({ q: submittedQuery })}` : ""}`}
        >Search all providers</a
      >
    </div>
  {/if}

  {#if submittedQuery}
    <div class="scroll-x filters" role="group" aria-label="Filter search results">
      <button
        class={["chip type-chip", { on: st.type === null }]}
        aria-pressed={st.type === null}
        onclick={() => (st.type = null)}
      >
        <LayoutGrid size={14} strokeWidth={1.8} aria-hidden="true" />
        <span>All</span>
      </button>
      {#each Object.entries(TYPE_GROUPS) as [t, { icon: Icon }] (t)}
        <button
          class={["chip type-chip", { on: st.type === t }]}
          aria-pressed={st.type === t}
          onclick={() => (st.type = st.type === t ? null : t)}
        >
          <Icon size={14} strokeWidth={1.8} aria-hidden="true" />
          <span>{t}</span>
        </button>
      {/each}
    </div>
  {/if}

  <div class="search-status" role="status" aria-atomic="true">
    {#if submittedQuery}
      {#if st.searching}<span class="spinner" aria-hidden="true"></span>{/if}
      <span
        >{st.searching
          ? `Searching for “${submittedQuery}”…`
          : `${resultCount} ${resultCount === 1 ? "result" : "results"} for “${submittedQuery}”`}</span
      >
    {/if}
  </div>

  {#if st.lost && visible.length}
    <LoadError title="The connection was lost before every provider had answered" onretry={again} />
  {/if}

  {#each visible as r (r.provider)}
    {@const all = st.expanded.includes(r.provider)}
    <h2 class="section-title">
      {r.provider} <span class="count">{r.items.length}</span>
    </h2>
    <div class="poster-grid results">
      {#each all ? r.items : r.items.slice(0, limit) as item (item.url)}
        <Poster
          provider={item.provider}
          url={item.url}
          name={item.name}
          poster={item.poster}
          meta={[item.year, item.type && typeLabel(item.type)].filter(Boolean).join(" · ")}
          quality={item.quality}
        />
      {/each}
    </div>
    {#if r.items.length > limit}
      <button
        class="link-btn more"
        type="button"
        aria-expanded={all}
        onclick={(e) => toggle(r.provider, e.currentTarget)}
        >{all ? "Show fewer" : `Show all ${r.items.length}`}<span class="sr-only">
          from {r.provider}</span
        ></button
      >
    {/if}
  {/each}

  {#if !st.searching && !page.url.searchParams.get("q")}
    {#if recentSearches.items.length}
      <div class="recent-heading">
        <h2 class="section-title" id="recent-searches">Recent searches</h2>
        <button
          class="link-btn"
          type="button"
          onclick={(e) => (clearing = { keyboard: e.detail === 0 })}>Clear</button
        >
      </div>
      <ul class="recent" aria-labelledby="recent-searches">
        {#each recentSearches.items as q, i (q)}
          <li>
            <button class="term" type="button" onclick={(e) => searchAgain(e, q)}>
              <History size={20} strokeWidth={1.8} aria-hidden="true" />
              <span><span class="sr-only">Search for </span>{q}</span>
            </button>
            <button
              class="remove"
              type="button"
              aria-label={`Remove ${q} from recent searches`}
              onclick={(e) => forget(e, q, i)}
              ><X size={18} strokeWidth={1.8} aria-hidden="true" /></button
            >
          </li>
        {/each}
      </ul>
    {:else}
      <div class="empty search-empty">
        <Search size={36} strokeWidth={1.8} aria-hidden="true" />
        <h2>What are you in the mood for?</h2>
        <p>Search for a movie, series, or anime to get started.</p>
      </div>
    {/if}
  {/if}

  {#if !st.searching && submittedQuery && !visible.length}
    <div class="empty search-empty">
      <Search size={32} strokeWidth={1.8} aria-hidden="true" />
      <h2>
        {#if filtered}
          No matching titles
        {:else if unfinished}
          Search couldn’t finish
        {:else}
          No titles match “{submittedQuery}”
        {/if}
      </h2>
      <p>
        {filtered
          ? "Try another content type or show all results."
          : !unfinished
            ? "Check the spelling or try fewer words."
            : st.lost
              ? "Couldn’t reach the server. Check your connection and try again."
              : st.errors.length
                ? "No provider answered. Try your search again."
                : "No provider answered. Check that a plugin is on."}
      </p>
      {#if filtered}
        <button class="btn" onclick={() => (st.type = null)}>Show all results</button>
      {:else if unfinished || st.errors.length}
        <button class="btn" onclick={again}
          ><RefreshCw size={16} aria-hidden="true" /> Try again</button
        >
        {#if unfinished && !st.lost && !st.errors.length}
          <a class="btn" href="/settings/plugins">Open plugins</a>
        {/if}
      {/if}
    </div>
  {/if}

  {#if st.errors.length && !st.searching}
    <details class={["errors", { centered: !visible.length }]}>
      <summary
        >{st.errors.length}
        {st.errors.length === 1 ? "provider" : "providers"} failed</summary
      >
      {#each st.errors as e (e.provider)}<div>
          <b>{e.provider}</b>: {e.error}
        </div>{/each}
    </details>
  {/if}
</div>

{#if clearing}
  <ConfirmDialog
    title="Clear recent searches?"
    confirm="Clear searches"
    onconfirm={clearRecent}
    oncancel={() => (clearing = undefined)}
  >
    <p>This removes every recent search saved in this browser.</p>
  </ConfirmDialog>
{/if}

<style>
  .search-scope {
    display: flex;
    align-items: center;
    flex-wrap: wrap;
    gap: 4px 14px;
    margin-top: 12px;
    color: var(--muted);
    font-size: var(--fs-body-sm);
  }
  .search-scope strong {
    color: var(--text);
    font-weight: 600;
  }
  .search-scope a {
    color: var(--accent);
    text-decoration: underline;
    text-underline-offset: 3px;
    text-decoration: underline;
    text-underline-offset: 3px;
  }
  /* The padding keeps the focus ring from being clipped by the scrolling row. */
  .filters {
    margin: 14px -4px 0;
    /* Room for the press area over and under the chips, which would otherwise scroll. */
    padding: 6px 4px;
    gap: 8px;
    scroll-padding-inline: 4px;
  }
  .search-status {
    display: flex;
    align-items: center;
    gap: 10px;
    margin-top: 16px;
    color: var(--muted);
    font-size: var(--fs-body-sm);
    overflow-wrap: anywhere;
  }
  /* "2019 · Anime movie" doesn't fit one line of a narrow card. */
  .results :global(.tile-meta) {
    height: auto;
    white-space: normal;
  }
  .recent-heading {
    display: flex;
    align-items: center;
    justify-content: space-between;
    gap: 16px;
    margin: 20px 0 4px;
  }
  .recent-heading h2 {
    margin: 0;
  }
  /* The rows reach past the text's edge, so that their icons line up with the heading. */
  .recent {
    list-style: none;
    margin: 0 -10px;
    padding: 0;
  }
  .recent li {
    display: flex;
    align-items: center;
    gap: 4px;
  }
  .term {
    display: flex;
    flex: 1;
    align-items: center;
    gap: 16px;
    min-width: 0;
    min-height: 52px;
    padding: 0 10px;
    border-radius: var(--radius-control);
    text-align: left;
  }
  .term :global(svg) {
    flex-shrink: 0;
    color: var(--muted);
  }
  .term > span {
    overflow: hidden;
    text-overflow: ellipsis;
    white-space: nowrap;
  }
  .remove {
    display: grid;
    place-items: center;
    flex-shrink: 0;
    width: 44px;
    height: 44px;
    border-radius: var(--radius-full);
    color: var(--muted);
  }
  .term:hover,
  .remove:hover {
    background: var(--surface-2);
    color: var(--text);
  }
  .search-empty {
    max-width: 480px;
    margin-inline: auto;
  }
  .search-empty h2 {
    color: var(--text);
    font-size: var(--fs-title);
    margin-top: 18px;
  }
  .search-empty p {
    font-size: var(--fs-body);
  }
  .search-empty h2 {
    overflow-wrap: anywhere;
  }
  .search-empty .btn + .btn {
    margin-left: 8px;
  }
  .more {
    margin-top: 8px;
  }
  .errors.centered {
    margin-top: 0;
    text-align: center;
  }
  .count {
    color: var(--faint);
    font-weight: 500;
    font-size: var(--fs-body);
  }
  .errors {
    margin-top: 28px;
    font-size: var(--fs-body-sm);
    color: var(--muted);
  }
  .errors summary {
    cursor: pointer;
    margin-bottom: 6px;
    min-height: 44px;
    padding-block: 12px;
  }
  .errors div {
    overflow-wrap: anywhere;
  }
</style>
