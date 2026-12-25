<script lang="ts">
  import { api } from "#lib/api";
  import PluginSettings from "#lib/components/PluginSettings.svelte";
  import { hasUpdate, linkWarning, otherProviders, type RepoAction } from "#lib/plugins";
  import type { PluginInfo } from "#lib/types";
  import { ChevronDown, CircleAlert, Puzzle } from "@lucide/svelte";

  let {
    plugin: p,
    open,
    change,
    working,
    building,
    changingPlugins,
    ontoggle,
    onenable,
    onaction,
  }: {
    plugin: PluginInfo;
    open: boolean;
    /** The state this plugin is being switched to, while that is in progress. */
    change: boolean | undefined;
    working: string | null;
    building: boolean;
    changingPlugins: boolean;
    ontoggle: () => void;
    onenable: (on: boolean) => void;
    onaction: RepoAction;
  } = $props();

  let failedIcon = $state<string | null>(null);

  const updating = $derived(working === p.id || (working === "all" && hasUpdate(p)));
  const busy = $derived(change !== undefined || updating);
  const locked = $derived(working !== null || changingPlugins || building);
  const held = $derived(busy || working !== null || building);
  const installable = $derived(p.status === "missing" && p.available != null && p.enabled);
  const providers = $derived(otherProviders(p));
  const meta = $derived(
    [
      p.version != null && `Version ${p.version}${hasUpdate(p) ? ` → ${p.available}` : ""}`,
      providers.join(", "),
      p.nsfw && "NSFW",
    ]
      .filter(Boolean)
      .join(" · "),
  );
  const problem = $derived(
    p.error ||
      (p.status === "error"
        ? "This plugin couldn't be loaded."
        : p.status === "missing"
          ? "Not installed yet."
          : null),
  );
  const warning = $derived(p.status === "loaded" ? linkWarning(p) : null);
</script>

<li>
  <div class="main">
    <button
      class="about"
      aria-expanded={open}
      aria-controls="plugin-details-{p.id}"
      onclick={ontoggle}
    >
      <span class="picture" aria-hidden="true">
        {#if p.iconUrl && failedIcon !== p.iconUrl}
          <img
            src={p.iconUrl}
            alt=""
            loading="lazy"
            referrerpolicy="no-referrer"
            onerror={() => (failedIcon = p.iconUrl!)}
          />
        {:else}<Puzzle size={20} strokeWidth={1.8} />{/if}
      </span>
      <span class="copy">
        <span class="name"
          >{p.name}<ChevronDown size={16} strokeWidth={2} aria-hidden="true" /></span
        >
        {#if meta}<span class="meta">{meta}</span>{/if}
      </span>
    </button>
    {#if hasUpdate(p) || installable}
      <button
        class="btn"
        onclick={() => onaction(p.id, () => api.updatePlugins([p.id]))}
        disabled={locked}
        aria-label="{installable ? 'Install' : 'Update'} {p.name}"
      >
        {#if updating}<span class="spinner" aria-hidden="true"
          ></span>{:else if installable}Install{:else}Update{/if}
      </button>
    {/if}
    <label class="switch">
      <input
        type="checkbox"
        role="switch"
        bind:checked={() => change ?? p.enabled, (on) => onenable(on)}
        onclick={(e) => held && e.preventDefault()}
        aria-disabled={held}
        aria-label="Turn on {p.name}"
        aria-describedby="plugin-state-{p.id}"
      />
    </label>
  </div>
  <div class="state" id="plugin-state-{p.id}" aria-live="polite">
    {#if busy}
      <p class="progress">
        <span class="spinner" aria-hidden="true"></span>{updating
          ? "Installing the new version…"
          : change
            ? "Turning on…"
            : "Turning off…"}
      </p>
    {:else if problem}
      <p class={{ error: p.enabled }}>
        <CircleAlert size={15} aria-hidden="true" /><span>{problem}</span>
      </p>
    {:else if warning}
      <p class="warning"><CircleAlert size={15} aria-hidden="true" /><span>{warning}</span></p>
    {/if}
  </div>
  {#if open}
    <div class="details" id="plugin-details-{p.id}">
      {#if p.description}<p>{p.description}</p>{/if}
      {#if p.linkage.length > 1}<pre>{p.linkage.join("\n")}</pre>{/if}
      {#if p.previous != null}
        <div>
          <button
            class="btn"
            onclick={() => onaction(p.id, () => api.rollbackPlugin(p.id))}
            disabled={locked}>Go back to version {p.previous}</button
          >
        </div>
      {/if}
      {#if p.status === "loaded" && !busy}
        <PluginSettings id={p.id} name={p.name} schema={p.settingsSchema ?? []} />
      {:else if !p.description && p.previous == null}
        <p>Turn it on to see its settings.</p>
      {/if}
    </div>
  {/if}
</li>

<style>
  li {
    min-width: 0;
    padding: 6px 16px 6px 0;
    background: var(--surface);
  }
  .main {
    display: flex;
    align-items: center;
    gap: 12px;
  }
  .about {
    display: flex;
    flex: 1;
    align-items: center;
    gap: 14px;
    min-width: 0;
    min-height: 52px;
    padding: 6px 0 6px 16px;
    border-radius: var(--radius-xs);
    text-align: left;
  }
  .about:focus-visible {
    outline-offset: -2px;
  }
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
  .copy {
    display: grid;
    gap: 2px;
    min-width: 0;
  }
  .name {
    display: flex;
    align-items: center;
    gap: 6px;
    font-size: var(--fs-body-app);
    font-weight: 500;
    line-height: 1.35;
    overflow-wrap: anywhere;
  }
  .name :global(svg) {
    color: var(--muted);
    transition: transform 150ms ease;
  }
  .about[aria-expanded="true"] .name :global(svg) {
    transform: rotate(180deg);
  }
  @media (hover: hover) {
    .about:hover .name {
      text-decoration: underline;
      text-underline-offset: 3px;
    }
  }
  .meta {
    display: -webkit-box;
    overflow: hidden;
    color: var(--muted);
    font-size: var(--fs-body-sm);
    line-height: 1.45;
    -webkit-line-clamp: 2;
    line-clamp: 2;
    -webkit-box-orient: vertical;
  }
  .main .btn {
    padding-inline: 14px;
    font-size: var(--fs-body);
  }
  .switch {
    display: grid;
    flex: none;
    place-items: center;
    min-height: 44px;
    cursor: pointer;
  }
  .state p {
    display: flex;
    align-items: flex-start;
    gap: 8px;
    margin: 0;
    padding: 2px 0 8px 70px;
    color: var(--muted);
    font-size: var(--fs-body-sm);
    line-height: 1.5;
    overflow-wrap: anywhere;
  }
  .state p > :global(svg) {
    margin-top: 2px;
  }
  .state .error {
    color: var(--danger);
  }
  .state .warning {
    color: var(--warning);
  }
  .spinner {
    width: 16px;
    height: 16px;
  }
  .details {
    display: grid;
    gap: 14px;
    padding: 6px 0 12px 70px;
  }
  .details p {
    max-width: 65ch;
    margin: 0;
    color: var(--muted);
    font-size: var(--fs-body);
  }
  pre {
    max-height: 320px;
    margin: 0;
    padding: 10px;
    overflow: auto;
    border-radius: var(--radius-sm);
    background: var(--bg);
    font-size: var(--fs-sm);
    white-space: pre-wrap;
  }
  @container (max-width: 480px) {
    .state p,
    .details {
      padding-left: 16px;
    }
  }
  @media (prefers-reduced-motion: reduce) {
    .name :global(svg) {
      transition: none;
    }
  }
</style>
