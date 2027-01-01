<script lang="ts">
  import { api } from "#lib/api";
  import { modal } from "#lib/dialog";
  import { LOCAL_KINDS } from "#lib/local";
  import type { LocalKind, LocalLibrary, LocalPlace } from "#lib/types";
  import { CornerLeftUp, Folder } from "@lucide/svelte";
  import { onMount } from "svelte";

  // Looks through the server's folders for one to add to the library.
  let {
    library,
    onadded,
    onclose,
  }: {
    library: LocalLibrary;
    onadded: (library: LocalLibrary) => void;
    onclose: () => void;
  } = $props();

  const id = $props.id();
  let place = $state.raw<LocalPlace | null>(null);
  let error = $state("");
  let loading = $state(false);
  let adding = $state(false);
  let kind = $state<LocalKind>("auto");
  let list = $state<HTMLElement>();
  /** Counts what was opened: an answer that comes after the next click is no longer wanted. */
  let asked = 0;

  /** There is a list of places to go back to. */
  let severalPlaces = $state(false);
  const here = $derived(place?.location ?? null);
  const parent = $derived(place?.parent ?? null);
  const added = $derived(library.folders.some((f) => f.location === here));
  const name = (path: string) => path.split(/[\\/]/).findLast(Boolean) ?? path;

  async function open(at: string | null, focus = true) {
    const turn = ++asked;
    loading = true;
    error = "";
    try {
      const found = await api.browseLocal(at);
      if (turn !== asked) return;
      place = found;
      if (at === null) severalPlaces = found.location == null;
      // The row that had the focus is gone.
      if (focus) list?.focus();
      list?.scrollTo(0, 0);
    } catch (e) {
      if (turn === asked) error = e instanceof Error ? e.message : "That folder can't be opened.";
    } finally {
      if (turn === asked) loading = false;
    }
  }
  onMount(() => void open(null, false));

  async function add() {
    if (here === null || adding) return;
    adding = true;
    error = "";
    try {
      onadded(await api.addLocalFolder(here, kind));
    } catch (e) {
      error = e instanceof Error ? e.message : "Couldn't add the folder. Try again.";
    } finally {
      adding = false;
    }
  }
</script>

<dialog
  class="dialog"
  {@attach modal}
  aria-labelledby="{id}-title"
  oncancel={(e) => {
    e.preventDefault();
    onclose();
  }}
  onclick={(e) => {
    if (e.target === e.currentTarget) onclose();
  }}
>
  <div class="dialog-content">
    <h2 class="dialog-title" id="{id}-title">Add a folder</h2>
    <p class="path" aria-live="polite">
      {here ?? "Folders on the server"}
    </p>
    <!-- svelte-ignore a11y_no_noninteractive_tabindex -- takes the focus when another folder opens -->
    <div
      class={["dialog-body", "folders", { loading }]}
      bind:this={list}
      tabindex="-1"
      role="group"
      aria-label={here ?? "Folders on the server"}
      aria-busy={loading}
    >
      {#if here !== null && (parent !== null || severalPlaces)}
        <button class="folder up" onclick={() => open(parent)}>
          <CornerLeftUp size={18} strokeWidth={1.8} aria-hidden="true" />
          <span>{parent === null ? "All places" : `Up to ${name(parent)}`}</span>
        </button>
      {/if}
      {#each place?.folders ?? [] as folder (folder.location)}
        <button class="folder" onclick={() => open(folder.location)}>
          <Folder size={18} strokeWidth={1.8} aria-hidden="true" />
          <span>{folder.name}</span>
        </button>
      {:else}
        <p class="empty">
          {#if !place}{loading ? "Loading…" : ""}{:else if here === null}The server has no folder it
            may use. Set <code>local.roots</code> in its config.toml.{:else}No folders in here.{/if}
        </p>
      {/each}
    </div>
    {#if error}<p class="error" role="alert">{error}</p>{/if}
    <label class="kind">
      <span>What is in it</span>
      <select bind:value={kind}>
        {#each LOCAL_KINDS as k (k.value)}<option value={k.value}>{k.label}</option>{/each}
      </select>
    </label>
    <div class="dialog-actions">
      <button class="btn" onclick={onclose}>Cancel</button>
      <button
        class="btn primary"
        disabled={here === null || added || adding || loading}
        onclick={add}
        >{adding ? "Adding…" : added ? "Already added" : here ? `Add ${name(here)}` : "Add"}</button
      >
    </div>
  </div>
</dialog>

<style>
  .path {
    margin: 4px 0 8px;
    color: var(--muted);
    font-size: var(--fs-body-sm);
    overflow-wrap: anywhere;
  }
  .folders {
    /* The same height for every folder, so the buttons below stay where they are. */
    height: 320px;
    margin-bottom: 12px;
    outline: none;
    transition: opacity 150ms;
  }
  .folders.loading {
    opacity: 0.6;
  }
  .folder {
    display: flex;
    align-items: center;
    gap: 12px;
    width: 100%;
    min-height: 44px;
    padding: 8px 12px;
    border-radius: var(--radius-control);
    color: var(--text);
    text-align: left;
  }
  .folder :global(svg) {
    flex: none;
    color: var(--muted);
  }
  .folder:hover {
    background: var(--surface-2);
  }
  .folder:focus-visible {
    outline-offset: -2px;
  }
  .up span,
  .empty {
    color: var(--muted);
  }
  .empty {
    padding: 12px;
  }
  .error {
    margin: 0 0 12px;
    color: var(--danger);
    font-size: var(--fs-body-sm);
    overflow-wrap: anywhere;
  }
  .kind {
    display: flex;
    flex-wrap: wrap;
    align-items: center;
    justify-content: space-between;
    gap: 8px 16px;
    margin-bottom: 16px;
    font-size: var(--fs-body);
    font-weight: 500;
  }
  .kind select {
    min-height: 44px;
  }
</style>
