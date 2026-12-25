<script lang="ts">
  import { filterPlugins, pluginCount, type PluginFilter, type RepoAction } from "#lib/plugins";
  import type { PluginInfo } from "#lib/types";
  import { Search } from "@lucide/svelte";
  import PluginRow from "./PluginRow.svelte";
  import Group from "./ui/Group.svelte";
  import RetryNotice from "./ui/RetryNotice.svelte";
  import Row from "./ui/Row.svelte";

  let {
    plugins,
    loading,
    failed,
    empty,
    changes,
    working,
    building,
    changingPlugins,
    onenable,
    onaction,
  }: {
    plugins: PluginInfo[];
    loading: boolean;
    failed: boolean;
    /** What to say when there is nothing to list. */
    empty: string;
    changes: Record<string, boolean>;
    working: string | null;
    building: boolean;
    changingPlugins: boolean;
    onenable: (plugins: PluginInfo[], on: boolean) => void;
    onaction: RepoAction;
  } = $props();

  let open = $state<string | null>(null);
  let search = $state("");
  let filter = $state<PluginFilter>("all");

  const off = $derived(plugins.filter((p) => !p.enabled));
  const visible = $derived(
    filterPlugins(plugins, search, filter, (id) => changes[id] !== undefined),
  );
  const narrowed = $derived(!!search.trim() || filter !== "all");
</script>

{#if loading}
  <Group><Row label="Loading plugins…" /></Group>
{:else if failed}
  <RetryNotice what="the plugins" />
{:else if !plugins.length}
  <Group><Row label={empty} /></Group>
{:else}
  <div class="list">
    {#if plugins.length > 6}
      <div class="tools">
        <label class="search">
          <Search size={18} strokeWidth={1.8} aria-hidden="true" />
          <input
            type="search"
            bind:value={search}
            placeholder="Find a plugin or provider"
            aria-label="Find a plugin or provider"
          />
        </label>
        <select bind:value={filter} aria-label="Plugins to show">
          <option value="all">All plugins</option>
          <option value="enabled">Turned on</option>
          <option value="disabled">Turned off</option>
          <option value="attention">Need attention</option>
        </select>
      </div>
    {/if}
    <div class="count">
      <p aria-live="polite">
        {narrowed ? `${visible.length} of ${plugins.length} plugins` : pluginCount(plugins)}
      </p>
      {#if off.length > 1 && !narrowed}
        <button
          class="link-btn"
          disabled={changingPlugins || working !== null || building}
          onclick={() => onenable(off, true)}
          >{off.length === plugins.length
            ? "Turn on all"
            : `Turn on the other ${off.length}`}</button
        >
      {/if}
    </div>
    {#if visible.length}
      <Group as="ul">
        {#each visible as p (p.id)}
          <PluginRow
            plugin={p}
            open={open === p.id}
            change={changes[p.id]}
            {working}
            {building}
            {changingPlugins}
            ontoggle={() => (open = open === p.id ? null : p.id)}
            onenable={(on) => onenable([p], on)}
            {onaction}
          />
        {/each}
      </Group>
    {:else}
      <Group>
        <Row label="No plugin matches">
          <button
            class="btn"
            onclick={() => {
              search = "";
              filter = "all";
            }}>Show all</button
          >
        </Row>
      </Group>
    {/if}
  </div>
{/if}

<style>
  .list {
    display: grid;
    gap: 8px;
    min-width: 0;
  }
  .tools {
    display: flex;
    flex-wrap: wrap;
    gap: 10px;
  }
  .search {
    position: relative;
    flex: 1 1 220px;
    min-width: 0;
    color: var(--muted);
  }
  .search > :global(svg) {
    position: absolute;
    top: 13px;
    left: 14px;
    pointer-events: none;
  }
  .search input {
    width: 100%;
    min-height: 44px;
    padding-left: 42px;
  }
  .tools select {
    flex: 0 1 168px;
  }
  .count {
    display: flex;
    align-items: center;
    justify-content: space-between;
    gap: 12px;
    padding-inline: 16px;
    color: var(--muted);
    font-size: var(--fs-body-sm);
  }
  .count p {
    margin: 0;
  }
  .count:has(button) {
    min-height: 44px;
  }
  @media (max-width: 480px) {
    .tools select {
      flex: 1 1 100%;
    }
  }
</style>
