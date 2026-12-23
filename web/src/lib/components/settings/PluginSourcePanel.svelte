<script lang="ts">
  import { api } from "#lib/api";
  import type { RepoAction } from "#lib/plugins";
  import type { PluginSource, PluginSourceMode, Settings, Status } from "#lib/types";
  import { ChevronDown } from "@lucide/svelte";

  let {
    src,
    status,
    working,
    locked,
    autoUpdate,
    onsource,
    onautoupdate,
    onaction,
  }: {
    src: PluginSource;
    status: Status | undefined;
    working: string | null;
    /** A plugin operation or build is running. */
    locked: boolean;
    /** Whether newer plugin versions install on their own. */
    autoUpdate: boolean;
    onsource: (patch: Partial<Settings>) => void;
    /** Resolves to the stored value once the save is over. */
    onautoupdate: (on: boolean) => Promise<boolean>;
    onaction: RepoAction;
  } = $props();

  const sources: { id: PluginSourceMode; label: string }[] = [
    { id: "repo", label: "Online repo (published plugins)" },
    { id: "dev", label: "Local extensions repo (built with gradle)" },
  ];

  const repo = $derived(src.mode === "repo");
  let log = $state<string | null>(null);

  const ago = (t: number) => {
    const m = Math.round((Date.now() - t) / 60000);
    if (m < 1) return "just now";
    if (m < 60) return `${m} min ago`;
    if (m < 1440) return `${Math.round(m / 60)} h ago`;
    return new Date(t).toLocaleDateString();
  };
</script>

<div class="plugin-source">
  <label class="stack">
    <b>Plugin source</b>
    {#if !status?.loopback}<small class="muted"
        >Only the desktop can change where plugins come from.</small
      >{/if}
    <select
      value={src.mode}
      disabled={!status?.loopback || locked}
      onchange={(e) => onsource({ plugin_source: e.currentTarget.value as PluginSourceMode })}
    >
      {#each sources as o (o.id)}<option value={o.id} disabled={o.id === "dev" && !src.devAvailable}
          >{o.label}{o.id === "dev" && !src.devAvailable ? " (not found)" : ""}</option
        >{/each}
    </select>
  </label>
  <details class="source-details">
    <summary
      >{repo ? "Repository details" : "Local build details"}<ChevronDown
        size={16}
        aria-hidden="true"
      /></summary
    >
    {#if repo}
      <div class="stack">
        <small class="muted"
          >Plugins are kept per repository. Removing a repository removes its plugins.</small
        >
      </div>
      <p class="muted small">
        {src.repoName ?? "The repo"}{src.checkedAt ? `, checked ${ago(src.checkedAt)}` : ""}.
        {#if status}{status.loaded} of {status.plugins} loaded.{/if}
        Downloaded jars are checked against the repo's hashes; the last two versions of each are kept
        for rollback.
      </p>
    {:else}
      <p class="muted small">
        Built from <code>{src.devPath}</code>. Any new
        <code>&lt;Name&gt;/build/&lt;Name&gt;.jar</code>
        there is reloaded automatically, so Rebuild (or
        <code>./gradlew :Name:make</code>
        for cross-platform plugins) is enough.
        {#if status}{status.loaded} of {status.plugins} loaded.{/if}
        <button
          class="link-btn"
          onclick={async () => (log = log === null ? await api.buildLog() : null)}
          >{log === null ? "Show build log" : "Hide build log"}</button
        >
      </p>
      {#if log !== null}<pre class="log">{log || "No build has run yet."}</pre>{/if}
    {/if}
  </details>
  {#if repo}
    <label class="toggle">
      <span
        ><b>Update plugins automatically</b><small
          >Checks the repo at startup and every few hours, and installs newer versions.</small
        ></span
      >
      <input
        type="checkbox"
        role="switch"
        checked={autoUpdate}
        onchange={async (e) => {
          const input = e.currentTarget;
          // A failed save leaves the setting as it was, so nothing else would move the switch back.
          input.checked = await onautoupdate(input.checked);
        }}
      />
    </label>
  {/if}
  {#if src.updates.length}
    <button
      class="btn start primary"
      onclick={() => onaction("all", () => api.updatePlugins())}
      disabled={locked}
    >
      {#if working === "all"}<span class="spinner"></span> Updating…{:else}<ChevronDown
          size={18}
          strokeWidth={1.8}
          aria-hidden="true"
        /> Update {src.updates.length} plugin{src.updates.length > 1 ? "s" : ""}{/if}
    </button>
  {/if}
  {#if src.error}<div class="source-error" role="alert">{src.error}</div>{/if}
</div>

<style>
  .small {
    font-size: 13.5px;
  }
  .toggle {
    display: flex;
    min-height: 44px;
    align-items: center;
    justify-content: space-between;
    gap: 16px;
    cursor: pointer;
  }
  .toggle span {
    display: flex;
    flex-direction: column;
    gap: 5px;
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
  input[type="checkbox"]:checked::after {
    transform: translateX(18px);
  }
  b {
    font-weight: 550;
    font-size: 14px;
  }
  .stack {
    display: flex;
    flex-direction: column;
    gap: 5px;
  }
  small {
    color: var(--muted);
    font-size: 13px;
  }
  code {
    font-size: 12.5px;
    word-break: break-all;
    color: var(--muted);
  }
  .start {
    align-self: flex-start;
  }
  .link-btn {
    color: var(--accent);
    font-weight: 600;
    min-height: 44px;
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
  .plugin-source {
    display: grid;
    gap: 12px;
    padding-bottom: 20px;
    border-bottom: 1px solid var(--line);
  }
  .source-details summary {
    display: flex;
    align-items: center;
    gap: 8px;
    width: fit-content;
    min-height: 36px;
    color: var(--muted);
    font-size: 13px;
    cursor: pointer;
    list-style: none;
  }
  .source-details summary::-webkit-details-marker {
    display: none;
  }
  .source-details summary:hover {
    color: var(--text);
  }
  .source-details[open] summary :global(svg) {
    transform: rotate(180deg);
  }
  .source-details[open] {
    display: grid;
    gap: 12px;
  }
  .source-details p {
    margin: 8px 0 0;
    line-height: 1.65;
  }
  .source-error {
    margin: 0;
    color: var(--danger);
    font-size: 12.5px;
    line-height: 1.6;
    overflow-wrap: anywhere;
  }
</style>
