<script lang="ts">
  import { createQuery, useQueryClient } from "@tanstack/svelte-query";
  import { untrack } from "svelte";
  import { api } from "#lib/api";
  import { Layers, Search } from "@lucide/svelte";
  import ContinueCard from "#lib/components/ContinueCard.svelte";
  import HomeHero from "#lib/components/HomeHero.svelte";
  import HomeShelf from "#lib/components/HomeShelf.svelte";
  import HomeRow from "#lib/components/HomeRow.svelte";
  import LoadError from "#lib/components/LoadError.svelte";
  import LoadingSkeleton from "#lib/components/LoadingSkeleton.svelte";
  import ProviderPicker from "#lib/components/ProviderPicker.svelte";
  import SearchField from "#lib/components/SearchField.svelte";
  import { recentSearches } from "#lib/recent-searches.svelte";
  import { homeEmptyState, homeStaleTime, statusInterval, type HomeEmpty } from "#lib/home";
  import { readLastSource, saveLastSource } from "#lib/home-hero";
  import { player } from "#lib/player.svelte";
  import { sources } from "#lib/sources.svelte";
  import type { ContinueEntry } from "#lib/types";
  import { webPlayer } from "#lib/web-player.svelte";

  const client = useQueryClient();
  const providers = createQuery(() => ({
    queryKey: ["providers"],
    queryFn: api.providers,
    staleTime: 30_000,
    // Keeps looking while there is nothing to show, so plugins appear as they load.
    refetchInterval: (query) =>
      query.state.data?.some((p) => p.hasMainPage) === false ? 4000 : false,
  }));
  const status = createQuery(() => ({
    queryKey: ["status"],
    queryFn: api.status,
    refetchInterval: (query) =>
      statusInterval(query.state.data, !!providers.data?.some((p) => p.hasMainPage)),
  }));
  // Plugins can be installed or removed with this page open (from another tab or device, or finishing late), and the
  // status says how many sources there are now.
  $effect(() => {
    const count = status.data?.providers;
    const listed = providers.data?.length;
    if (count === undefined || listed === undefined || count === listed) return;
    untrack(
      () => void client.invalidateQueries({ queryKey: ["providers"] }, { cancelRefetch: false }),
    );
  });
  const continueQ = createQuery(() => ({ queryKey: ["continue"], queryFn: api.continueWatching }));
  // Something can be resumed from here, so progress moves while this page stays open. Derived, so that position
  // ticks don't refetch.
  const playback = $derived(
    `${webPlayer.open}\n${player.state.data}\n${player.state.status === "idle"}`,
  );
  $effect(() => {
    void playback;
    untrack(
      () => void client.invalidateQueries({ queryKey: ["continue"] }, { cancelRefetch: false }),
    );
  });

  const withHome = $derived((providers.data ?? []).filter((p) => p.hasMainPage));
  const nothing = $derived(providers.isSuccess && !withHome.length);
  const plugins = createQuery(() => ({
    queryKey: ["plugins"],
    queryFn: api.plugins,
    enabled: nothing,
    refetchInterval: 4000,
  }));
  const pluginSource = createQuery(() => ({
    queryKey: ["plugin-source"],
    queryFn: api.pluginSource,
    enabled: nothing,
    refetchInterval: 4000,
  }));
  const emptyState = $derived(homeEmptyState(status.data, plugins.data, pluginSource.data));
  const emptyError = $derived(status.error ?? plugins.error ?? pluginSource.error);
  const EMPTY_COPY: Record<Exclude<HomeEmpty, "loading">, { title: string; text: string }> = {
    "no-repos": {
      title: "Add a repository to start browsing",
      text: "Plugins come from the repositories you add.",
    },
    "no-plugins": {
      title: "No plugins found",
      text: "Open plugins to check where they come from.",
    },
    "none-enabled": {
      title: "Turn on a plugin to start browsing",
      text: "None of your plugins is on yet.",
    },
    failed: {
      title: "Your plugins couldn’t load",
      text: "Open plugins to see what went wrong.",
    },
    "no-home": {
      title: "Nothing to browse",
      text: "The plugins that are on have no home page. Search still works with them.",
    },
  };

  let chosen = $state<string | null>(read());
  const current = $derived(withHome.find((p) => p.name === chosen) ?? withHome[0]);
  let query = $state("");
  let picker = $state<ReturnType<typeof ProviderPicker>>();

  // The hero stands above the page's column, and takes the heading's place while it is there.
  const heroPossible = $derived(providers.isPending || !!current);
  let heroShown = $state(false);
  const hero = $derived(heroPossible && heroShown);
  /** While the sources load, the one shown last time is the likely one. */
  const lastSource = readLastSource();
  const heroSource = $derived(current?.name ?? lastSource ?? chosen ?? undefined);
  $effect(() => {
    if (current) saveLastSource(current.name);
  });

  function read() {
    try {
      return localStorage.getItem("home-provider");
    } catch {
      return null;
    }
  }
  function choose(name: string) {
    chosen = name;
    try {
      localStorage.setItem("home-provider", name);
    } catch {
      // Private mode: the choice just isn't remembered.
    }
  }

  function resume(c: ContinueEntry) {
    void sources.play({
      provider: c.provider,
      url: c.url,
      data: c.episodeData,
      title: c.title,
      label: c.episodeLabel,
    });
  }

  const sections = createQuery(() => ({
    queryKey: ["home-sections", current?.name],
    queryFn: () => api.homeSections(current!.name),
    enabled: !!current,
    staleTime: homeStaleTime(current?.name, 10),
  }));

  /** How each row turned out: its error, or null once loaded. Keyed by source and section. */
  let results = $state<Record<string, string | null | undefined>>({});
  const resultKey = (index: number) => JSON.stringify([current?.name, index]);
  const outcomes = $derived((sections.data ?? []).map((s) => results[resultKey(s.index)]));
  const allFailed = $derived(!!outcomes.length && outcomes.every((o) => typeof o === "string"));
  // Once a row has failed and none has worked, the rest are asked too, to tell a bad row from a dead source.
  const probe = $derived(
    outcomes.some((o) => typeof o === "string") && !outcomes.some((o) => o === null),
  );

  function retrySource() {
    void sections.refetch();
    void client.refetchQueries({ queryKey: ["home-pages", current?.name] });
  }
</script>

<svelte:head><title>Home · Cloudstream</title></svelte:head>

{#snippet broken(message: string)}
  <LoadError
    block
    title={`${current?.name} isn’t responding properly`}
    {message}
    onretry={retrySource}
    onchange={() => picker?.show()}
  />
{/snippet}

{#snippet search()}
  {#if current}
    <div class="search-here">
      <SearchField
        joined
        bind:value={query}
        label={`Search ${current.name}`}
        action="/search"
        onsubmit={() => recentSearches.add(query)}
      >
        <input type="hidden" name="provider" value={current.name} />
      </SearchField>
    </div>
    <!-- A phone has no room for the field. -->
    <a
      class="search-link"
      href={`/search?${new URLSearchParams({ provider: current.name })}`}
      aria-label={`Search ${current.name}`}
    >
      <Search size={20} strokeWidth={1.8} aria-hidden="true" />
    </a>
  {/if}
{/snippet}

{#if hero}<h1 class="sr-only">Home</h1>{/if}
{#if heroPossible}
  {#key heroSource}
    <HomeHero
      source={heroSource}
      section={sections.data?.[0]}
      failed={sections.isError || sections.data?.length === 0}
      bind:shown={heroShown}
    />
  {/key}
{/if}

<div class={["page home", { "with-hero": hero }]}>
  {#if !hero}
    <div class="page-heading">
      <h1 class="page-title">Home</h1>
      <p>Your next watch starts here.</p>
    </div>
  {/if}

  {#if providers.isPending}
    <LoadingSkeleton variant="home" />
  {:else if providers.isError}
    <LoadError
      block
      title="Couldn’t load sources"
      message={providers.error.message}
      onretry={() => providers.refetch()}
    />
  {:else if nothing && emptyError}
    <LoadError
      block
      title="Couldn’t check your plugins"
      message={emptyError.message}
      onretry={() => {
        void status.refetch();
        void plugins.refetch();
        void pluginSource.refetch();
      }}
    />
  {:else if nothing}
    <div class="empty nothing" role="status">
      {#if emptyState === "loading"}
        <span class="spinner" aria-hidden="true"></span>
        <h2>Loading your plugins…</h2>
        <p>This can take a few minutes the first time.</p>
      {:else}
        <Layers size={32} strokeWidth={1.8} aria-hidden="true" />
        <h2>{EMPTY_COPY[emptyState].title}</h2>
        <p>{EMPTY_COPY[emptyState].text}</p>
        <a class="btn primary" href="/settings/plugins">Open plugins</a>
      {/if}
    </div>
  {:else}
    <ProviderPicker
      bind:this={picker}
      providers={withHome}
      {current}
      onchoose={choose}
      aside={search}
    />

    {#if status.data?.building}
      <div class="building"><span class="spinner"></span> Building plugins…</div>
    {/if}

    {#if continueQ.data?.length}
      <HomeShelf title="Continue watching">
        {#each continueQ.data as c (c.provider + c.url)}
          <ContinueCard entry={c} onplay={() => resume(c)} />
        {/each}
      </HomeShelf>
    {/if}

    {#if current}
      {#key current.name}
        {#if sections.data}
          {#if allFailed}
            {@render broken(outcomes[0]!)}
          {/if}
          <div hidden={allFailed}>
            {#each sections.data as s, i (s.index)}
              <HomeRow
                provider={current.name}
                section={s}
                eager={probe || (hero && i === 0)}
                onresult={(error) => (results[resultKey(s.index)] = error)}
              />
            {:else}
              <div class="empty">
                <h2>No collections available</h2>
                <p class="muted">Try another source to find something to watch.</p>
                <div class="empty-actions">
                  <button class="btn" onclick={() => sections.refetch()}>Refresh collections</button
                  >
                  <button class="btn" onclick={() => picker?.show()}>Change source</button>
                </div>
              </div>
            {/each}
          </div>
        {:else if sections.isError}
          {@render broken(sections.error.message)}
        {:else}
          <LoadingSkeleton variant="home" showProviders={false} />
        {/if}
      {/key}
    {/if}
  {/if}
</div>

<style>
  /* The hero is above; the source row follows it closely. */
  .page.with-hero {
    padding-top: 16px;
  }
  .search-link {
    position: relative;
    display: none;
    place-items: center;
    width: 48px;
    height: 40px;
    border-radius: var(--radius-full);
    color: var(--text);
  }
  /* A press on the pill's edge counts too. */
  .search-link::after {
    content: "";
    position: absolute;
    inset: -4px -4px -4px 0;
  }
  .search-link:active {
    background: var(--accent-soft);
  }
  .search-link:focus-visible {
    outline: 2px solid var(--accent);
    outline-offset: -2px;
  }
  @media (max-width: 599px) {
    .search-here {
      display: none;
    }
    .search-link {
      display: grid;
    }
    /* The titles should start near the top. */
    .page-heading {
      margin-bottom: 14px;
    }
    .page-heading p {
      display: none;
    }
    .page-heading .page-title {
      margin-bottom: 0;
    }
  }
  /* There is room for the source row, 48 high, at the end of what comes before it: the heading or, 16 above its foot,
     the hero. It lets presses through to the hero beside its controls. */
  @media (min-width: 900px) {
    .home :global(.source-row) {
      position: relative;
      justify-content: flex-end;
      margin: calc(-28px - 48px) 0 28px;
      pointer-events: none;
    }
    .home :global(.source-row > *) {
      pointer-events: auto;
    }
    .with-hero :global(.source-row) {
      /* A little lighter than the navigation, for the foot of the hero is all but black. */
      --pill-bg: color-mix(in srgb, white 8%, var(--glass));
      --pill-blur: blur(24px) saturate(1.4);
      --pill-shadow: 0 8px 28px rgb(0 0 0 / 0.3);
      --muted: var(--on-glass);
      margin: calc(-16px - 48px - 16px) 0 40px;
    }
  }
  .building {
    display: flex;
    gap: 8px;
    margin-top: 16px;
    align-items: center;
    font-size: var(--fs-body-sm);
    color: var(--muted);
  }
  .building .spinner {
    width: 14px;
    height: 14px;
  }
  .nothing {
    display: flex;
    flex-direction: column;
    align-items: center;
    gap: 12px;
    max-width: 440px;
    margin: 24px auto 0;
  }
  .nothing h2 {
    color: var(--text);
    font-size: var(--fs-title);
  }
  .nothing p {
    margin: 0;
  }
  .empty-actions {
    display: flex;
    flex-wrap: wrap;
    justify-content: center;
    gap: 10px;
  }
</style>
