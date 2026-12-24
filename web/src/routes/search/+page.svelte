<script lang="ts">
  import LoadError from "#lib/components/LoadError.svelte";
  import Poster from "#lib/components/Poster.svelte";
  import { searchState } from "#lib/search-state.svelte";
  import { typeLabel } from "#lib/type-label";
  import type { SearchItem } from "#lib/types";
  import { goto } from "$app/navigation";
  import { page } from "$app/state";
  import { RefreshCw, Search } from "@lucide/svelte";
  import { tick, untrack } from "svelte";
  import { MediaQuery } from "svelte/reactivity";

  const st = searchState;
  const provider = $derived(page.url.searchParams.get("provider") || "");
  // The URL holds the submitted query; the input keeps its own draft across navigation.
  const urlQuery = () => page.url.searchParams.get("q") ?? "";

  const TYPE_GROUPS: Record<string, string[]> = {
    Movies: ["Movie", "AnimeMovie"],
    Series: ["TvSeries", "AsianDrama", "Cartoon", "Documentary"],
    Anime: ["Anime", "OVA", "AnimeMovie"],
    Live: ["Live"],
  };
  const matches = (i: SearchItem) => !st.type || TYPE_GROUPS[st.type].includes(i.type ?? "");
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

  function submit(e: SubmitEvent) {
    e.preventDefault();
    const q = st.draft.trim();
    if (urlQuery() === q) st.run(q, provider, true);
    else {
      const params = new URLSearchParams();
      if (provider) params.set("provider", provider);
      if (q) params.set("q", q);
      goto(`/search?${params}`, { replace: true });
    }
  }

  /** Emptying the box starts over instead of leaving the last results under it. */
  function emptied(e: Event & { currentTarget: HTMLInputElement }) {
    if (!e.currentTarget.value && urlQuery())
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

<div class="page">
  <div class="page-heading">
    <h1 class="page-title">Search</h1>
    <p>
      {provider ? `Find a title on ${provider}.` : "Find a title across your providers."}
    </p>
  </div>
  <form class="box" onsubmit={submit} role="search">
    <Search size={20} strokeWidth={1.8} aria-hidden="true" />
    <input
      type="search"
      placeholder={provider ? `Search ${provider}` : "Search every provider"}
      bind:value={st.draft}
      oninput={emptied}
      enterkeyhint="search"
      aria-label="Search"
    />
    <button
      class="search-submit"
      type="submit"
      disabled={!st.draft.trim()}
      aria-label="Submit search"
    >
      <Search size={18} strokeWidth={1.8} aria-hidden="true" />
      <span>Search</span>
    </button>
  </form>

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
        class="chip"
        class:on={st.type === null}
        aria-pressed={st.type === null}
        onclick={() => (st.type = null)}>All</button
      >
      {#each Object.keys(TYPE_GROUPS) as t (t)}
        <button
          class="chip"
          class:on={st.type === t}
          aria-pressed={st.type === t}
          onclick={() => (st.type = st.type === t ? null : t)}>{t}</button
        >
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
    <div class="results-grid">
      {#each all ? r.items : r.items.slice(0, limit) as item (item.url)}
        <Poster
          provider={item.provider}
          url={item.url}
          name={item.name}
          poster={item.poster}
          meta={[item.year, item.type && typeLabel(item.type)].filter(Boolean).join(" · ")}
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
    <div class="empty search-empty">
      <Search size={36} strokeWidth={1.8} aria-hidden="true" />
      <h2>What are you in the mood for?</h2>
      <p>Search for a movie, series, or anime to get started.</p>
    </div>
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

<style>
  .box {
    display: flex;
    align-items: center;
    gap: 10px;
    background: var(--surface-2);
    border: 1px solid var(--line);
    border-radius: var(--radius);
    padding: 6px 6px 6px 16px;
    color: var(--muted);
  }
  .box:focus-within {
    border-color: var(--accent);
    outline: 2px solid var(--accent);
    outline-offset: 3px;
  }
  .box input:focus-visible {
    outline: none;
  }
  .box input {
    flex: 1;
    border: 0;
    background: none;
    min-width: 0;
    width: 100%;
    height: 44px;
    padding: 0;
    font-size: 16px;
  }
  .search-scope {
    display: flex;
    align-items: center;
    flex-wrap: wrap;
    gap: 4px 14px;
    margin-top: 12px;
    color: var(--muted);
    font-size: 13px;
  }
  .search-scope strong {
    color: var(--text);
    font-weight: 600;
  }
  .search-scope a {
    color: var(--accent);
    text-decoration: underline;
    text-underline-offset: 3px;
  }
  /* The padding keeps the focus ring from being clipped by the scrolling row. */
  .filters {
    margin: 16px -4px 0;
    padding: 4px;
    gap: 8px;
    scroll-padding-inline: 4px;
  }
  .search-submit {
    display: inline-flex;
    align-items: center;
    justify-content: center;
    gap: 8px;
    flex-shrink: 0;
    min-height: 44px;
    padding-inline: 16px;
    border-radius: var(--radius-sm);
    background: var(--accent);
    color: var(--accent-ink);
    font-weight: 650;
    font-size: 14px;
  }
  .search-submit:hover:not(:disabled) {
    filter: brightness(1.06);
  }
  .search-submit:disabled {
    background: var(--surface-3);
    color: var(--muted);
    cursor: default;
  }
  .search-status {
    display: flex;
    align-items: center;
    gap: 10px;
    margin-top: 16px;
    color: var(--muted);
    font-size: 13px;
    overflow-wrap: anywhere;
  }
  .results-grid {
    display: grid;
    grid-template-columns: repeat(auto-fill, minmax(132px, 1fr));
    gap: 24px 16px;
  }
  .results-grid :global(.card) {
    --card-w: 100%;
    min-width: 0;
  }
  /* "2019 · Anime movie" doesn't fit one line of a narrow card. */
  .results-grid :global(.meta) {
    white-space: normal;
  }
  .search-empty {
    max-width: 480px;
    margin-inline: auto;
  }
  .search-empty h2 {
    color: var(--text);
    font-size: 20px;
    margin-top: 18px;
  }
  .search-empty p {
    font-size: 14px;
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
    font-size: 14px;
  }
  .errors {
    margin-top: 28px;
    font-size: 13px;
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
  @media (max-width: 599px) {
    /* Narrow enough for three across, so six titles make two rows. */
    .results-grid {
      grid-template-columns: repeat(auto-fill, minmax(96px, 1fr));
      gap: 20px 12px;
    }
  }
  @media (min-width: 900px) {
    .results-grid {
      grid-template-columns: repeat(auto-fill, minmax(164px, 1fr));
    }
  }
  @media (max-width: 599px) {
    .search-submit {
      width: 44px;
      padding: 0;
    }
    .search-submit span {
      display: none;
    }
  }
</style>
