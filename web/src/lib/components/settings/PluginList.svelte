<script lang="ts">
  import { filterPlugins, groupPlugins, type PluginFilter, type RepoAction } from "#lib/plugins";
  import type { PluginInfo, PluginSource } from "#lib/types";
  import { Search } from "@lucide/svelte";
  import PluginRow from "./PluginRow.svelte";

  // Search, filter and the open row reset whenever the list is shown again (entering a repository).
  let {
    plugins,
    loading,
    failed,
    onretry,
    src,
    selectedRepo,
    changes,
    errors,
    working,
    building,
    changingPlugins,
    onenable,
    onaction,
  }: {
    plugins: PluginInfo[];
    loading: boolean;
    failed: boolean;
    onretry: () => void;
    src: PluginSource | undefined;
    /** Repo mode: the repository being browsed; only its plugins are listed. */
    selectedRepo: string | null;
    changes: Record<string, boolean>;
    errors: Record<string, string>;
    working: string | null;
    building: boolean;
    changingPlugins: boolean;
    onenable: (plugin: PluginInfo, enabled: boolean) => void;
    onaction: RepoAction;
  } = $props();

  let openPlugin = $state<string | null>(null);
  let search = $state("");
  let filter = $state<PluginFilter>("all");

  const scoped = $derived(
    src?.mode === "repo" && selectedRepo ? plugins.filter((p) => p.repo === selectedRepo) : plugins,
  );
  const visible = $derived(
    filterPlugins(scoped, search, filter, (id) => changes[id] !== undefined),
  );
  const groups = $derived(groupPlugins(visible, src));
</script>

{#if loading}
  <div class="plugin-skeleton" role="status">
    <span class="sr-only">Loading plugins…</span>
    {#each [0, 1, 2] as row (row)}<div><span></span><span></span></div>{/each}
  </div>
{:else if failed}
  <div class="plugin-empty" role="alert">
    <p>Could not load plugins. Check your connection and try again.</p>
    <button class="btn" onclick={onretry}>Try again</button>
  </div>
{:else if !scoped.length}
  <p class="muted small">No plugins found in this source.</p>
{:else}
  <div class="plugin-tools">
    <label class="plugin-search">
      <Search size={18} aria-hidden="true" />
      <input
        type="search"
        bind:value={search}
        placeholder="Search plugins or providers"
        aria-label="Search plugins or providers"
      />
    </label>
    <select bind:value={filter} aria-label="Filter plugins">
      <option value="all">All plugins</option>
      <option value="enabled">Enabled</option>
      <option value="disabled">Disabled</option>
      <option value="attention">Needs attention</option>
    </select>
  </div>
  <div class="plugin-list-heading">
    <p class="plugin-count" aria-live="polite">
      {search.trim() || filter !== "all" ? `${visible.length} of ${scoped.length}` : scoped.length} plugins
    </p>
    <span>{scoped.filter((p) => p.status === "loaded").length} loaded</span>
  </div>
  {#if !visible.length}
    <div class="plugin-empty">
      <p>No plugins match your search and filter.</p>
      <button
        class="link-btn"
        onclick={() => {
          search = "";
          filter = "all";
        }}>Clear search and filter</button
      >
    </div>
  {/if}
  {#each groups as g (g.key)}
    {#if g.label && !selectedRepo}<h3 class="plugin-group" title={g.key}>
        {g.label}<span>{g.plugins.length}</span>
      </h3>{/if}
    <ul class="plugins">
      {#each g.plugins as p (p.id)}
        <PluginRow
          plugin={p}
          open={openPlugin === p.id}
          change={changes[p.id]}
          error={errors[p.id]}
          {working}
          {building}
          {changingPlugins}
          ontoggle={() => (openPlugin = openPlugin === p.id ? null : p.id)}
          onenable={(enabled) => onenable(p, enabled)}
          {onaction}
        />
      {/each}
    </ul>
  {/each}
{/if}

<style>
  .small {
    font-size: 13.5px;
  }
  .link-btn {
    color: var(--accent);
    font-weight: 600;
    min-height: 44px;
  }
  .plugins {
    list-style: none;
    margin: 0;
    padding: 0;
  }
  .plugin-group {
    display: flex;
    align-items: baseline;
    gap: 8px;
    margin: 28px 0 0;
    font-size: 13px;
    font-weight: 600;
    letter-spacing: 0.02em;
    color: var(--text);
  }
  .plugin-group span {
    color: var(--muted);
    font-weight: 400;
  }
  .plugin-tools {
    display: flex;
    flex-wrap: wrap;
    gap: 12px;
    align-items: center;
  }
  .plugin-search {
    position: relative;
    flex: 1 1 220px;
    min-width: 0;
  }
  .plugin-search > :global(svg) {
    position: absolute;
    left: 14px;
    top: 14px;
    color: var(--muted);
    pointer-events: none;
  }
  .plugin-search input {
    width: 100%;
    padding-left: 42px;
  }
  .plugin-tools select {
    flex: 0 1 180px;
  }
  .plugin-list-heading {
    display: flex;
    align-items: center;
    justify-content: space-between;
    gap: 12px;
    color: var(--muted);
    font-size: 12.5px;
    margin-bottom: -16px;
  }
  .plugin-count {
    margin: 0;
  }
  .plugin-empty {
    padding: 20px 0;
  }
  .plugin-empty p {
    margin: 0 0 10px;
  }
  .plugin-skeleton {
    display: grid;
    gap: 1px;
  }
  .plugin-skeleton > div {
    display: flex;
    align-items: center;
    gap: 14px;
    padding: 20px 0;
    border-bottom: 1px solid var(--line);
  }
  .plugin-skeleton span:not(.sr-only) {
    width: 48px;
    height: 48px;
    border-radius: var(--radius-sm);
    background: var(--surface-2);
  }
  .plugin-skeleton span + span {
    width: 45%;
    height: 32px;
  }
  @media (max-width: 480px) {
    .plugin-tools select {
      flex: 1 1 100%;
    }
  }
  @media (max-width: 699px) {
    .plugin-tools {
      margin-top: 4px;
    }
  }
</style>
