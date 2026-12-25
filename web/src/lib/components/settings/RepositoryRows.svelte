<script lang="ts">
  import type { Repository } from "#lib/plugins";
  import { ChevronRight, Layers } from "@lucide/svelte";
  import Row from "./ui/Row.svelte";

  let {
    repos,
    adding,
    locked,
    href,
    describe,
    onadd,
  }: {
    repos: Repository[];
    adding: boolean;
    /** Another plugin operation is running, so the list can't change. */
    locked: boolean;
    href: (url: string) => string;
    describe: (repo: Repository) => string;
    /** Resolves true once the repository is added. */
    onadd: (url: string) => Promise<boolean>;
  } = $props();

  const id = $props.id();
  let address = $state("");
  let failedIcons = $state<Record<string, string>>({});

  async function add(event: SubmitEvent) {
    event.preventDefault();
    const url = address.trim();
    if (url && (await onadd(url))) address = "";
  }
</script>

{#each repos as repo (repo.url)}
  <Row as="a" active href={href(repo.url)} label={repo.name}>
    {#snippet lead()}
      <span class="picture" aria-hidden="true">
        {#if repo.iconUrl && failedIcons[repo.url] !== repo.iconUrl}
          <img
            src={repo.iconUrl}
            alt=""
            loading="lazy"
            referrerpolicy="no-referrer"
            onerror={() => (failedIcons[repo.url] = repo.iconUrl!)}
          />
        {:else}<Layers size={20} strokeWidth={1.8} />{/if}
      </span>
    {/snippet}
    {#snippet help()}
      {#if repo.error}<span class="error">{repo.error}</span>
      {:else}{describe(repo)}{/if}
    {/snippet}
    <span class="chevron"><ChevronRight size={18} strokeWidth={1.8} aria-hidden="true" /></span>
  </Row>
{/each}
<form onsubmit={add}>
  <label for="{id}-address">{repos.length ? "Add a repository" : "Add your first repository"}</label
  >
  <span class="field">
    <input
      id="{id}-address"
      type="text"
      inputmode="url"
      autocapitalize="off"
      spellcheck="false"
      placeholder="URL or shortcode"
      disabled={locked}
      bind:value={address}
    />
    <button class="btn" disabled={!address.trim() || locked}
      >{#if adding}<span class="spinner"></span> Adding…{:else}Add{/if}</button
    >
  </span>
</form>

<style>
  .picture {
    display: grid;
    flex: none;
    place-items: center;
    width: 40px;
    height: 40px;
    overflow: hidden;
    border-radius: var(--radius-sm);
    background: var(--surface-2);
    color: var(--muted);
  }
  img {
    width: 100%;
    height: 100%;
    object-fit: contain;
  }
  .error {
    color: var(--danger);
  }
  .chevron {
    color: var(--muted);
  }
  form {
    display: grid;
    grid-template-columns: minmax(0, 1fr);
    gap: 10px;
    padding: 14px 16px 16px;
    background: var(--surface);
  }
  label {
    font-size: var(--fs-body-app);
    font-weight: 500;
  }
  .field {
    display: flex;
    gap: 8px;
  }
  .field input {
    flex: 1;
    min-width: 0;
    min-height: 44px;
  }
  .spinner {
    width: 16px;
    height: 16px;
  }
</style>
