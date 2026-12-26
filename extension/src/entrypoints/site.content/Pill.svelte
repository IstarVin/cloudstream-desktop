<script lang="ts">
  import { ChevronDown, CircleAlert, CircleCheck, EyeOff, LoaderCircle, X } from "@lucide/svelte";
  import DeviceList from "../../components/DeviceList.svelte";
  import Logo from "../../components/Logo.svelte";
  import { send } from "../../lib/messages";
  import type { DeviceInfo } from "../../lib/types";

  let { provider, onclose }: { provider: { name: string }; onclose: () => void } = $props();

  let menuOpen = $state(false);
  let devices = $state<DeviceInfo[] | null>(null);
  let loading = $state(false);
  let busy = $state<string | null>(null);
  let opening = $state(false);
  let status = $state<{ ok: boolean; text: string } | null>(null);
  let statusTimer: ReturnType<typeof setTimeout> | undefined;

  function show(next: { ok: boolean; text: string }) {
    status = next;
    clearTimeout(statusTimer);
    statusTimer = setTimeout(() => (status = null), next.ok ? 4000 : 9000);
  }

  // location.href at click time, so single-page sites that change the URL without reloading still work.
  async function open() {
    opening = true;
    const r = await send("open", { url: location.href }).catch((e) => ({
      ok: false as const,
      error: String(e),
    }));
    opening = false;
    if (!r.ok) show({ ok: false, text: r.error });
  }

  async function toggleMenu() {
    menuOpen = !menuOpen;
    if (!menuOpen) return;
    loading = true;
    const r = await send("devices", {}).catch(() => null);
    loading = false;
    if (r?.ok) devices = r.devices;
    else if (r) show({ ok: false, text: r.error });
  }

  async function play(d: DeviceInfo) {
    busy = d.id;
    const r = await send("play", { url: location.href, device: d.id }).catch((e) => ({
      ok: false as const,
      error: String(e),
    }));
    busy = null;
    menuOpen = false;
    show(r.ok ? { ok: true, text: r.message } : { ok: false, text: r.error });
  }

  async function hideHere() {
    try {
      await send("hide", { url: location.href, hidden: true });
      onclose();
    } catch (e) {
      menuOpen = false;
      show({ ok: false, text: String(e) });
    }
  }

  function onkeydown(e: KeyboardEvent) {
    if (e.key === "Escape" && menuOpen) menuOpen = false;
  }
</script>

<svelte:window {onkeydown} />

<div class="wrap">
  {#if status}
    <p class={["status", status.ok ? "ok" : "bad"]} role="status">
      {#if !status.ok}<CircleAlert
          size={18}
          strokeWidth={1.8}
          aria-hidden="true"
        />{:else}<CircleCheck size={18} strokeWidth={1.8} aria-hidden="true" />{/if}
      <span>{status.text}</span>
    </p>
  {/if}

  {#if menuOpen}
    <div class="menu" role="group" aria-label="Play on">
      <p class="label">Play on</p>
      <DeviceList {devices} {loading} {busy} onpick={play} />
      <div class="sep"></div>
      <button class="item" onclick={hideHere}>
        <EyeOff size={20} strokeWidth={1.8} aria-hidden="true" /> Hide on this site
      </button>
    </div>
  {/if}

  <div class="pill">
    <button
      class="main"
      onclick={open}
      disabled={opening}
      title="Open this page in Cloudstream ({provider.name})"
    >
      {#if opening}
        <LoaderCircle class="spin" size={20} strokeWidth={1.8} aria-hidden="true" />
      {:else}
        <Logo size={20} />
      {/if}
      <span>Open in Cloudstream</span>
    </button>
    <button
      class="more"
      onclick={toggleMenu}
      aria-expanded={menuOpen}
      title="Play on a device"
      aria-label="Play on a device"
    >
      <ChevronDown size={16} strokeWidth={2} aria-hidden="true" class={menuOpen ? "flip" : ""} />
    </button>
    <button class="close" onclick={onclose} title="Close" aria-label="Close">
      <X size={14} strokeWidth={2} aria-hidden="true" />
    </button>
  </div>
</div>

<style>
  .wrap {
    position: fixed;
    right: 16px;
    bottom: 16px;
    z-index: 2147483646;
    display: flex;
    flex-direction: column;
    align-items: flex-end;
    gap: 8px;
    max-width: calc(100vw - 32px);
    color: var(--text);
    font: var(--fs-body) / 1.4 var(--font);
    -webkit-font-smoothing: antialiased;
  }
  .wrap :global(*) {
    box-sizing: border-box;
  }
  .wrap :global(svg) {
    flex: none;
  }
  button {
    border: 0;
    background: transparent;
    color: inherit;
    font: inherit;
    cursor: pointer;
    transition: background-color 150ms;
  }
  /* Inside, because the pill would cut it off. */
  button:focus-visible {
    outline: 2px solid var(--accent);
    outline-offset: -2px;
  }
  /* The app's floating navigation: frosted glass with an edge that catches light from above. */
  .pill {
    position: relative;
    display: flex;
    height: 48px;
    padding: 4px;
    border-radius: var(--radius-full);
    background: var(--glass);
    -webkit-backdrop-filter: blur(24px) saturate(1.4);
    backdrop-filter: blur(24px) saturate(1.4);
    box-shadow: 0 8px 28px rgb(0 0 0 / 0.45);
  }
  .pill::before {
    content: "";
    position: absolute;
    inset: 0;
    padding: 1px;
    border-radius: inherit;
    background: linear-gradient(rgb(255 255 255 / 0.27), rgb(255 255 255 / 0.04));
    mask:
      linear-gradient(#000 0 0) content-box exclude,
      linear-gradient(#000 0 0);
    pointer-events: none;
  }
  .main,
  .more,
  .close {
    display: flex;
    align-items: center;
    justify-content: center;
    border-radius: var(--radius-full);
  }
  .main {
    gap: 10px;
    padding: 0 14px;
    font-weight: 600;
    white-space: nowrap;
  }
  .more,
  .close {
    width: 40px;
    padding: 0;
    color: var(--on-glass);
  }
  .main:hover:not(:disabled),
  .more:hover,
  .close:hover {
    background: rgb(255 255 255 / 0.1);
    color: var(--text);
  }
  .more[aria-expanded="true"] {
    background: var(--accent-soft);
    color: var(--accent);
  }
  .main:disabled {
    cursor: progress;
  }
  .more :global(svg) {
    transition: transform 150ms;
  }
  .more :global(.flip) {
    transform: rotate(180deg);
  }
  .menu,
  .status {
    border: 1px solid transparent;
    background:
      linear-gradient(var(--menu), var(--menu)) padding-box,
      var(--edge) border-box,
      var(--menu);
    box-shadow: 0 12px 40px rgb(0 0 0 / 0.5);
  }
  .menu {
    width: 280px;
    max-width: 100%;
    max-height: min(480px, calc(100vh - 96px));
    padding: 6px;
    border-radius: var(--radius-menu);
    overflow-y: auto;
  }
  .label {
    margin: 0;
    padding: 8px 12px 6px;
    color: var(--muted);
    font-size: var(--fs-body-sm);
    font-weight: 600;
  }
  .sep {
    height: 1px;
    margin: 6px 12px;
    background: var(--hairline);
  }
  .item {
    display: flex;
    align-items: center;
    gap: 12px;
    width: 100%;
    min-height: 44px;
    padding: 0 12px;
    border-radius: var(--radius-item);
    font-size: var(--fs-body-app);
    font-weight: 500;
    text-align: left;
  }
  .item:hover {
    background: var(--surface-3);
  }
  .status {
    display: flex;
    align-items: flex-start;
    gap: 10px;
    max-width: min(340px, 100%);
    margin: 0;
    padding: 12px 16px;
    border-radius: var(--radius-control);
    line-height: 20px;
    overflow-wrap: anywhere;
  }
  .status :global(svg) {
    margin-top: 1px;
  }
  .ok :global(svg) {
    color: var(--good);
  }
  .bad :global(svg) {
    color: var(--danger);
  }
  @media (prefers-reduced-motion: reduce) {
    button,
    .more :global(svg) {
      transition: none;
    }
  }
</style>
