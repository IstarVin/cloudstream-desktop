<script lang="ts">
  import { hostOf } from "#lib/plugins";
  import type { PluginSource } from "#lib/types";
  import { ChevronRight, Layers, Trash2 } from "@lucide/svelte";

  let {
    urls,
    src,
    adding,
    locked,
    onselect,
    onadd,
    onremove,
  }: {
    urls: string[];
    src: PluginSource | undefined;
    /** A repository is being added. */
    adding: boolean;
    /** Another plugin operation is running, so the list can't change. */
    locked: boolean;
    onselect: (url: string) => void;
    /** Resolves true once the repository is added. */
    onadd: (url: string) => Promise<boolean>;
    onremove: (url: string) => void;
  } = $props();

  let newUrl = $state("");
  let failedIcons = $state<Record<string, string>>({});

  async function add() {
    const u = newUrl.trim();
    if (u && (await onadd(u))) newUrl = "";
  }
</script>

<div class="repositories">
  <div class="repositories-heading">
    <h3>Repositories <span>{urls.length}</span></h3>
    <p>Select a repository to manage its plugins.</p>
  </div>
  <div class="repository-list">
    {#each urls as u (u)}
      {@const info = src?.repos?.find((r) => r.url === u)}
      <div class="repository-row">
        <button class="repository-open" onclick={() => onselect(u)}>
          <span class="plugin-icon" aria-hidden="true">
            {#if info?.iconUrl && failedIcons[u] !== info.iconUrl}
              <img
                src={info.iconUrl}
                alt=""
                width="40"
                height="40"
                loading="lazy"
                referrerpolicy="no-referrer"
                onerror={() => {
                  failedIcons[u] = info.iconUrl!;
                }}
              />
            {:else}<Layers size={21} />{/if}
          </span>
          <span class="repo-id"
            ><b>{info?.name || hostOf(u)}</b><small title={u}>{u}</small>{#if info?.error}<small
                class="repo-error">{info.error}</small
              >{/if}</span
          >
          <ChevronRight class="repository-chevron" size={18} aria-hidden="true" />
        </button>
        <button
          class="repository-remove"
          aria-label="Remove repository {info?.name || hostOf(u)}"
          disabled={locked}
          onclick={() => onremove(u)}><Trash2 size={19} aria-hidden="true" /></button
        >
      </div>
    {/each}
    {#if !urls.length}<p class="repository-empty">
        No repositories added yet. Add one below to get started.
      </p>{/if}
  </div>
  <form
    class="repo-add"
    onsubmit={(e) => {
      e.preventDefault();
      void add();
    }}
  >
    <label class="repo-input">
      <span>Add a repository</span>
      <input
        type="text"
        placeholder="Repository URL or shortcode"
        disabled={locked}
        bind:value={newUrl}
      />
    </label>
    <button class="btn" type="submit" disabled={!newUrl.trim() || locked}
      >{adding ? "Loading…" : "Add"}</button
    >
  </form>
  {#if adding}<p class="muted small" role="status">Loading repository…</p>{/if}
</div>

<style>
  .small {
    font-size: 13.5px;
  }
  b {
    font-weight: 550;
    font-size: 14px;
  }
  small {
    color: var(--muted);
    font-size: 13px;
  }
  .repositories {
    margin-top: 4px;
  }
  .repositories h3 {
    margin: 0;
    color: var(--text);
    font-size: 16px;
    font-weight: 600;
  }
  .repositories h3 span {
    margin-left: 6px;
    color: var(--muted);
    font-size: 13px;
    font-weight: 500;
  }
  .repositories-heading p {
    margin: 5px 0 16px;
    color: var(--muted);
    font-size: 13px;
  }
  .repository-list {
    border-block: 1px solid var(--line);
  }
  .repository-row {
    display: flex;
    align-items: center;
    gap: 8px;
  }
  .repository-row + .repository-row {
    border-top: 1px solid var(--line);
  }
  .repository-open {
    display: flex;
    align-items: center;
    gap: 16px;
    flex: 1;
    min-width: 0;
    padding: 14px 8px;
    text-align: left;
    color: inherit;
    background: none;
    border: 0;
    cursor: pointer;
  }
  .repository-open:hover b {
    color: var(--accent);
  }
  .repository-open:hover :global(.repository-chevron) {
    color: var(--accent);
  }
  .repository-open :global(.repository-chevron) {
    flex-shrink: 0;
    color: var(--muted);
  }
  .repository-open small {
    overflow: hidden;
    text-overflow: ellipsis;
    white-space: nowrap;
  }
  .repository-open small.repo-error {
    display: flex;
    margin: 6px 0 0;
    color: var(--danger);
    font-size: 12.5px;
    line-height: 1.6;
  }
  .repository-remove {
    display: grid;
    place-items: center;
    width: 44px;
    height: 44px;
    color: var(--text);
    background: none;
    border: 0;
    border-radius: var(--radius-sm);
    cursor: pointer;
  }
  .repository-remove:not(:disabled):hover {
    color: var(--text);
    background: var(--surface-3);
  }
  .repository-remove:disabled {
    opacity: 0.5;
    cursor: default;
  }
  .repo-add {
    display: flex;
    gap: 8px;
    align-items: end;
    margin-top: 24px;
  }
  .repo-input {
    display: grid;
    flex: 1;
    min-width: 0;
    gap: 8px;
    font-size: 14px;
    font-weight: 550;
  }
  .repo-input input {
    width: 100%;
  }
  .repository-empty {
    margin: 0;
    padding: 20px 8px;
    color: var(--muted);
    font-size: 13px;
  }
  .repo-id {
    flex: 1;
    display: flex;
    flex-direction: column;
    gap: 2px;
    min-width: 0;
  }
  .plugin-icon {
    display: grid;
    place-items: center;
    flex-shrink: 0;
    width: 48px;
    height: 48px;
    border-radius: var(--radius-sm);
    background: var(--surface-2);
    color: var(--muted);
    overflow: hidden;
  }
  .plugin-icon img {
    width: 40px;
    height: 40px;
    object-fit: contain;
  }
</style>
