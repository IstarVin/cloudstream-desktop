<script lang="ts">
  import { api } from "#lib/api";
  import PluginSettings from "#lib/components/PluginSettings.svelte";
  import { hasUpdate, linkWarning, type RepoAction } from "#lib/plugins";
  import type { PluginInfo } from "#lib/types";
  import { ChevronDown, CircleAlert, Puzzle } from "@lucide/svelte";

  let {
    plugin: p,
    open,
    change,
    error,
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
    /** Why the last enable or disable failed. */
    error: string | undefined;
    working: string | null;
    building: boolean;
    changingPlugins: boolean;
    ontoggle: () => void;
    onenable: (enabled: boolean) => void;
    onaction: RepoAction;
  } = $props();

  let failedIcon = $state<string | null>(null);

  const changing = $derived(change !== undefined);
  const updating = $derived(working === p.id || (working === "all" && hasUpdate(p)));
  const busy = $derived(changing || updating);
  const warning = $derived(p.status === "loaded" ? linkWarning(p) : null);
  const locked = $derived(working !== null || changingPlugins || building);
</script>

<li class={{ "plugin-busy": busy }}>
  <div class="p-row">
    <button
      class="p-name"
      aria-expanded={open}
      aria-controls="plugin-details-{p.id}"
      onclick={ontoggle}
    >
      <span class="plugin-icon" aria-hidden="true">
        {#if p.iconUrl && failedIcon !== p.iconUrl}
          <img
            src={p.iconUrl}
            alt=""
            width="40"
            height="40"
            loading="lazy"
            referrerpolicy="no-referrer"
            onerror={() => {
              failedIcon = p.iconUrl!;
            }}
          />
        {:else}<Puzzle size={23} strokeWidth={1.6} />{/if}
      </span>
      <span class="plugin-copy">
        <span class="plugin-title"><b>{p.name}</b><ChevronDown size={15} aria-hidden="true" /></span
        >
        <span class="plugin-meta"
          >{p.version != null ? `v${p.version}` : "Version unavailable"}{hasUpdate(p)
            ? ` → v${p.available}`
            : ""}{p.providers.length ? ` · ${p.providers.join(", ")}` : ""}{p.nsfw
            ? " · NSFW"
            : ""}</span
        >
      </span>
    </button>
    <div class="plugin-actions">
      {#if hasUpdate(p) || (p.status === "missing" && p.available != null && p.enabled)}
        <button
          class="btn small-btn"
          onclick={() => onaction(p.id, () => api.updatePlugins([p.id]))}
          disabled={locked}
        >
          {#if updating}<span class="spinner" aria-hidden="true"></span>{/if}{p.status === "missing"
            ? "Install"
            : "Update"}
        </button>
      {/if}
      <label class="plugin-toggle">
        <input
          type="checkbox"
          role="switch"
          bind:checked={() => change ?? p.enabled, (checked) => onenable(checked)}
          disabled={busy || working !== null || building}
          aria-label="Enable {p.name}"
          aria-describedby="plugin-state-{p.id}"
        />
      </label>
    </div>
  </div>
  <div class="plugin-feedback" id="plugin-state-{p.id}" aria-live="polite">
    {#if busy}<p class="p-progress">
        {changing
          ? change
            ? "Loading the plugin and its providers…"
            : "Unloading the plugin and its providers…"
          : "Downloading and loading the plugin…"}
      </p>
    {:else if error || p.error}<p class="p-error">
        <CircleAlert size={15} aria-hidden="true" />{error || p.error}
      </p>
    {:else if p.status === "error"}<p class="p-error">
        <CircleAlert size={15} aria-hidden="true" />Failed to load this plugin.
      </p>
    {:else if p.status === "missing"}<p class="p-warn">
        <CircleAlert size={15} aria-hidden="true" />Plugin not installed.
      </p>
    {:else if warning}<p class="p-warn">
        <CircleAlert size={15} aria-hidden="true" />{warning}
      </p>{/if}
  </div>
  {#if open}
    <div class="p-more" id="plugin-details-{p.id}">
      {#if p.description}<p class="muted small">
          {p.description}
        </p>{/if}
      {#if p.linkage.length > 1}
        <pre class="log">{p.linkage.join("\n")}</pre>
      {/if}
      {#if p.previous != null}
        <button
          class="link-btn"
          onclick={() => onaction(p.id, () => api.rollbackPlugin(p.id))}
          disabled={locked}>Roll back to v{p.previous}</button
        >
      {/if}
      {#if p.status === "loaded" && !busy}<PluginSettings
          id={p.id}
          name={p.name}
          schema={p.settingsSchema ?? []}
        />{/if}
    </div>
  {/if}
</li>

<style>
  li {
    border-bottom: 1px solid var(--line);
    padding: 12px 0;
  }
  .small {
    font-size: 13.5px;
  }
  input[type="checkbox"] {
    appearance: none;
    width: 46px;
    height: 28px;
    border-radius: 999px;
    background: var(--surface-3);
    position: relative;
    flex-shrink: 0;
    cursor: pointer;
    padding: 0;
    border: 1px solid var(--muted);
    transition: background 0.15s;
  }
  input[type="checkbox"]::after {
    content: "";
    position: absolute;
    top: 2px;
    left: 2px;
    width: 22px;
    height: 22px;
    border-radius: 50%;
    background: #fff;
    transition: transform 0.15s;
  }
  input[type="checkbox"]:checked {
    background: var(--accent);
    border-color: var(--accent);
  }
  input[type="checkbox"]:disabled {
    opacity: 0.5;
    cursor: wait;
  }
  input[type="checkbox"]:checked::after {
    transform: translateX(18px);
  }
  .link-btn {
    color: var(--accent);
    font-weight: 600;
    min-height: 44px;
  }
  .link-btn:disabled {
    opacity: 0.5;
  }
  .small-btn {
    padding: 6px 12px;
    font-size: 13px;
    flex-shrink: 0;
  }
  .log {
    max-height: 320px;
    overflow: auto;
    font-size: 11.5px;
    background: var(--bg);
    border-radius: 8px;
    padding: 10px;
    white-space: pre-wrap;
    margin: 0;
  }
  .p-row {
    display: flex;
    align-items: center;
    flex-wrap: wrap;
    gap: 8px 16px;
  }
  .p-name {
    display: flex;
    align-items: center;
    gap: 14px;
    flex: 1 1 180px;
    min-width: 0;
    text-align: left;
    padding: 4px 0;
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
  .plugin-copy {
    display: flex;
    flex-direction: column;
    gap: 5px;
    min-width: 0;
  }
  .plugin-title {
    display: flex;
    align-items: center;
    gap: 8px;
  }
  .plugin-title b {
    overflow-wrap: anywhere;
    font-weight: 600;
    font-size: 14px;
  }
  .plugin-title :global(svg) {
    flex-shrink: 0;
    color: var(--muted);
    transition: transform 150ms ease;
  }
  .p-name[aria-expanded="true"] .plugin-title :global(svg) {
    transform: rotate(180deg);
  }
  .p-name:hover .plugin-title {
    color: var(--accent);
  }
  .plugin-meta {
    color: var(--muted);
    font-size: 12.5px;
    overflow: hidden;
    text-overflow: ellipsis;
    white-space: nowrap;
  }
  .p-progress {
    color: var(--accent);
  }
  .plugin-actions {
    display: flex;
    align-items: center;
    gap: 16px;
    flex-shrink: 0;
    margin-left: auto;
  }
  .plugin-toggle {
    display: flex;
    align-items: center;
    justify-content: flex-end;
    gap: 10px;
    min-height: 44px;
    font-size: 12px;
    color: var(--muted);
    cursor: pointer;
  }
  .plugin-busy .plugin-toggle {
    color: var(--accent);
    cursor: wait;
  }
  .plugin-feedback,
  .p-more {
    margin-left: 62px;
  }
  .p-progress,
  .p-error,
  .p-warn {
    display: flex;
    align-items: flex-start;
    gap: 7px;
    margin: 6px 0 0;
    font-size: 12.5px;
    line-height: 1.6;
    overflow-wrap: anywhere;
  }
  .p-error {
    color: var(--danger);
  }
  .p-warn {
    color: #f2c14e;
  }
  .p-error :global(svg),
  .p-warn :global(svg) {
    flex-shrink: 0;
    margin-top: 2px;
  }
  .p-more {
    display: grid;
    gap: 12px;
    margin-top: 12px;
    padding: 0 0 4px;
  }
  @media (max-width: 480px) {
    .plugin-meta {
      white-space: normal;
      overflow-wrap: anywhere;
    }
    .plugin-actions {
      gap: 10px;
    }
  }
  @media (prefers-reduced-motion: reduce) {
    .plugin-toggle input,
    .plugin-toggle input::after,
    .plugin-title :global(svg) {
      transition: none;
    }
  }
  @media (max-width: 359px) {
    .p-row {
      gap: 8px;
    }
    .small-btn {
      padding-inline: 8px;
    }
  }
</style>
