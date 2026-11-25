<script lang="ts">
  import { api } from "#lib/api";
  import { toasts } from "#lib/toast.svelte";
  import type { BrowserMode, BrowserStatus, Settings } from "#lib/types";
  import { Square } from "@lucide/svelte";
  import { useQueryClient } from "@tanstack/svelte-query";

  let {
    settings,
    browser: b,
    hidden,
    save,
  }: {
    settings: Settings;
    browser: BrowserStatus;
    hidden: boolean;
    save: (patch: Partial<Settings>) => Promise<void>;
  } = $props();
  const client = useQueryClient();

  async function browserAction(fn: () => Promise<BrowserStatus>) {
    try {
      client.setQueryData(["browser"], await fn());
    } catch (e) {
      toasts.error(e);
    }
  }

  const modes: { id: BrowserMode; label: string }[] = [
    { id: "headless", label: "Headless (no window)" },
    { id: "xvfb", label: "Virtual display (Xvfb)" },
    { id: "headed", label: "Visible window" },
  ];

  /** The server stops a running browser so the next request starts it in the new mode. */
  async function setMode(mode: BrowserMode) {
    await save({ chromium_mode: mode });
    client.invalidateQueries({ queryKey: ["browser"] });
  }

  function browserState(b: BrowserStatus) {
    if (!b.executable) return "Chromium isn't installed";
    if (!b.running) return "Not running; it starts when a plugin needs it";
    return `Running ${b.mode === "headed" ? "in a visible window" : b.mode === "xvfb" ? "on a virtual display" : "headless"}`;
  }
</script>

<section {hidden} aria-labelledby="browser-heading">
  <div class="row-head">
    <div class="section-heading">
      <h2 id="browser-heading">Browser</h2>
      <p>Handle sites that need a real browser.</p>
    </div>
    {#if b.running}<button class="btn" onclick={() => browserAction(api.stopBrowser)}
        ><Square size={16} strokeWidth={1.8} aria-hidden="true" /> Stop</button
      >{/if}
  </div>
  <p class="muted small">
    Chromium passes Cloudflare checks and loads pages that need a real browser. {browserState(b)}.
  </p>
  {#if b.error}<div class="p-error flush">{b.error}</div>{/if}
  <label class="stack">
    <b>Mode</b>
    <small class="muted"
      >Cloudflare's Turnstile often refuses headless browsers. A virtual display passes more checks
      without a window; a visible window lets you click through them yourself. Checks that still
      fail show a Solve button.</small
    >
    <select
      value={settings.chromium_mode}
      onchange={(e) => setMode(e.currentTarget.value as BrowserMode)}
    >
      {#each modes as m (m.id)}<option value={m.id}>{m.label}</option>{/each}
    </select>
  </label>
  {#if b.clearances.length}
    <div class="stack">
      <b>Saved Cloudflare clearances</b>
      <small class="muted">Reused until the site refuses them. Forget one to solve it again.</small>
      <ul class="hosts">
        {#each b.clearances as host (host)}
          <li>
            <span>{host}</span><button
              class="link-btn"
              onclick={() => browserAction(() => api.forgetClearance(host))}>Forget</button
            >
          </li>
        {/each}
      </ul>
    </div>
  {/if}
</section>

<style>
  .row-head {
    display: flex;
    align-items: flex-start;
    justify-content: space-between;
    gap: 20px;
    padding-bottom: 20px;
    border-bottom: 1px solid var(--line);
  }
  .row-head .section-heading {
    border: 0;
    padding: 0;
  }
  .small {
    font-size: 13.5px;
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
  .p-error {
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
  .p-error.flush {
    margin: 0;
  }
  .link-btn {
    color: var(--accent);
    font-weight: 600;
    min-height: 44px;
  }
  .link-btn:disabled {
    opacity: 0.5;
  }
  .hosts {
    list-style: none;
    margin: 4px 0 0;
    padding: 0;
  }
  .hosts li {
    display: flex;
    justify-content: space-between;
    align-items: center;
    padding: 2px 0;
    gap: 16px;
    border-top: 1px solid var(--line);
    font-size: 14px;
  }
  .hosts li span {
    overflow-wrap: anywhere;
    min-width: 0;
  }
  @media (max-width: 699px) {
    .row-head {
      flex-wrap: wrap;
      gap: 16px;
    }
  }
</style>
