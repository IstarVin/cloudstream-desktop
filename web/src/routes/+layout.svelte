<script lang="ts">
  import { onMount, untrack } from "svelte";
  import { api } from "#lib/api";
  import { cast } from "#lib/cast.svelte";
  import DeviceRequestPrompt from "#lib/components/DeviceRequestPrompt.svelte";
  import CastButton from "#lib/components/CastButton.svelte";
  import BrowserChecks from "#lib/components/BrowserChecks.svelte";
  import NowPlaying from "#lib/components/NowPlaying.svelte";
  import Pairing from "#lib/components/Pairing.svelte";
  import { downloads } from "#lib/downloads.svelte";
  import SourcesSheet from "#lib/components/SourcesSheet.svelte";
  import WebPlayer from "#lib/components/player/WebPlayer.svelte";
  import { bindCastDevices, playTarget } from "#lib/play-target.svelte";
  import { player } from "#lib/player.svelte";
  import { sources } from "#lib/sources.svelte";
  import { toasts } from "#lib/toast.svelte";
  import { webPlayer } from "#lib/web-player.svelte";
  import { rememberTab, restoreScroll, saveScroll, tabUrl } from "#lib/view-state";
  import { beforeNavigate, afterNavigate } from "$app/navigation";
  import { page } from "$app/state";
  import {
    CircleAlert,
    CircleCheck,
    Download,
    House,
    Library,
    Play,
    Search,
    Settings2,
    X,
  } from "@lucide/svelte";
  import { QueryClient, QueryClientProvider } from "@tanstack/svelte-query";
  import "@fontsource-variable/inter";
  import "../app.css";
  import type { LayoutProps } from "./$types";

  let { children }: LayoutProps = $props();

  const client = new QueryClient({
    defaultOptions: { queries: { retry: 1, refetchOnWindowFocus: false } },
  });

  bindCastDevices();

  let authed = $state<boolean | null>(null);
  /** This server approves devices itself, so other devices' sign-in requests show up here. */
  let localAuth = $state(false);
  let claimError = $state("");

  /**
   * The one-time link the server logs when nobody is signed in carries its code in the fragment (`#claim=…`), which the
   * browser never sends. Strip it from the address bar first so it doesn't linger in history, then trade it for a session.
   */
  async function claimFromLink() {
    const code = new URLSearchParams(location.hash.slice(1)).get("claim");
    if (!code) return;
    history.replaceState(history.state, "", location.pathname + location.search);
    try {
      await api.claim(code, "Web browser");
    } catch (e) {
      claimError = e instanceof Error ? e.message : "This sign-in link didn't work.";
    }
  }

  claimFromLink()
    .then(() => api.authStatus())
    .then((s) => {
      authed = s.authed;
      localAuth = s.mode === "local";
      if (s.authed) {
        player.start();
        void playTarget.refresh();
      }
    })
    .catch(() => (authed = false));

  onMount(() => {
    const expired = () => {
      location.reload();
    };
    window.addEventListener("auth-expired", expired);
    return () => window.removeEventListener("auth-expired", expired);
  });

  // Whether downloads are on decides if their stream is opened; asked until the server answers.
  $effect(() => {
    if (!authed || downloads.tools) return;
    void untrack(() => downloads.refreshTools());
    const retry = setInterval(() => void downloads.refreshTools(), 15_000);
    return () => clearInterval(retry);
  });
  // The nav badge counts active downloads. Following them holds an event stream, one of the few connections a browser
  // allows per host, so only a visible tab does, and only when the server has downloads turned on.
  const followDownloads = $derived(!!authed && downloads.tools?.enabled === true);
  $effect(() => (followDownloads ? untrack(() => downloads.useWhileVisible()) : undefined));
  const activeDownloads = $derived(downloads.activeCount);
  /** The browser player covers the page, so nothing behind it can be focused or read. */
  const covered = $derived(webPlayer.open && !webPlayer.minimized);

  const nav = [
    { href: "/", label: "Home", icon: House },
    { href: "/search", label: "Search", icon: Search },
    { href: "/library", label: "Library", icon: Library },
    { href: "/downloads", label: "Downloads", icon: Download },
    { href: "/settings", label: "Settings", icon: Settings2 },
  ];

  // Native-app feel: every screen keeps its scroll position, and a tab reopens on the screen you left.
  if (typeof history !== "undefined") history.scrollRestoration = "manual";
  beforeNavigate(({ from }) => {
    if (from) saveScroll(from.url);
  });
  afterNavigate(({ to }) => {
    if (!to) return;
    const tab = nav.find((n) => isActive(n.href, to.url.pathname));
    if (tab) rememberTab(tab.href, to.url);
    restoreScroll(to.url);
  });
  const isActive = (href: string, path = page.url.pathname) =>
    href === "/" ? path === "/" : path.startsWith(href);
</script>

{#if authed === false}
  <Pairing notice={claimError} />
{:else if authed}
  <QueryClientProvider {client}>
    <div inert={covered}>
      <a class="skip-link" href="#main-content">Skip to content</a>
      <div class={["shell", { "with-bar": player.active }]}>
        <nav aria-label="Main">
          <a class="brand" href="/" aria-label="Cloudstream Desktop, go to Home">
            <span class="brand-icon"
              ><Play size={20} fill="currentColor" strokeWidth={1.8} aria-hidden="true" /></span
            >
            <span class="brand-name">Cloudstream<span>Desktop</span></span>
          </a>
          {#each nav as n (n.href)}
            <a
              class={[
                "nav-link",
                { active: isActive(n.href), "nav-settings": n.href === "/settings" },
              ]}
              href={isActive(n.href) ? n.href : tabUrl(n.href)}
              aria-current={isActive(n.href) ? "page" : undefined}
            >
              <span class="nav-icon"
                ><n.icon size={22} strokeWidth={1.8} aria-hidden="true" />
                {#if n.href === "/downloads" && activeDownloads > 0}
                  <span class="nav-badge" aria-hidden="true">{activeDownloads}</span>
                {/if}
              </span>
              <span>{n.label}</span>
              {#if n.href === "/downloads" && activeDownloads > 0}
                <span class="sr-only">, {activeDownloads} active</span>
              {/if}
              <span class="nav-indicator" aria-hidden="true"></span>
            </a>
          {/each}
        </nav>
        <main id="main-content" tabindex="-1">
          <CastButton class="cast-top" />
          <BrowserChecks />
          {@render children()}
        </main>
      </div>
      <NowPlaying />
    </div>
    <WebPlayer />
    {#if cast.needsTap && webPlayer.open}
      <button class="cast-tap" onclick={() => cast.tapToPlay()}>
        <Play size={22} fill="currentColor" strokeWidth={1.8} aria-hidden="true" />
        <span
          ><b>Cast from another device</b><small
            >Tap to start: browsers need a tap before playing sound.</small
          ></span
        >
      </button>
    {/if}
    <SourcesSheet />
    {#if localAuth}<DeviceRequestPrompt />{/if}
  </QueryClientProvider>
{:else}
  <div class="app-loading" role="status">
    <div class="spinner"></div>
    <span>Opening Cloudstream…</span>
  </div>
{/if}

<div class={["toasts", { "with-bar": player.active }]} aria-live="polite" aria-relevant="additions">
  {#each toasts.items as t (t.id)}
    <div
      class={["toast", { error: t.error, held: t.held.length > 0 }]}
      style:--toast-ms="{t.duration}ms"
      role="presentation"
      onpointerenter={(e) => {
        // A tap enters but may never leave, which would hold the toast for good.
        if (e.pointerType === "mouse") toasts.pause(t.id, "pointer");
      }}
      onpointerleave={(e) => {
        if (e.pointerType === "mouse") toasts.resume(t.id, "pointer");
      }}
      onfocusin={() => toasts.pause(t.id, "focus")}
      onfocusout={(e) => {
        if (!e.currentTarget.contains(e.relatedTarget as Node | null)) toasts.resume(t.id, "focus");
      }}
    >
      <span class="toast-icon" aria-hidden="true">
        {#if t.error}<CircleAlert size={20} />{:else if t.icon === "download"}<Download
            size={20}
          />{:else}<CircleCheck size={20} />{/if}
      </span>
      <div class="toast-body">
        <p class="toast-text">{t.text}</p>
        {#if t.detail}<p class="toast-detail">{t.detail}</p>{/if}
      </div>
      <!-- The sources sheet is modal, so nothing here can be clicked while it is open. -->
      {#if t.action && !sources.open}
        {@const action = t.action}
        {#if "href" in action}
          <a class="toast-action" href={action.href} onclick={() => toasts.dismiss(t.id)}
            >{action.label}</a
          >
        {:else}
          <button
            class="toast-action"
            onclick={() => {
              action.onclick();
              toasts.dismiss(t.id);
            }}>{action.label}</button
          >
        {/if}
      {/if}
      <button
        class="toast-dismiss"
        aria-label="Dismiss notification"
        onclick={() => toasts.dismiss(t.id)}
      >
        <X size={18} aria-hidden="true" />
      </button>
      <span class="toast-timer" aria-hidden="true"></span>
    </div>
  {/each}
</div>

<style>
  .skip-link {
    position: fixed;
    top: 12px;
    left: 12px;
    z-index: 200;
    padding: 12px 18px;
    border-radius: var(--radius-control);
    background: var(--accent);
    color: var(--accent-ink);
    transform: translateY(-180%);
  }
  .skip-link:focus {
    transform: translateY(0);
  }
  .app-loading {
    min-height: 100dvh;
    display: flex;
    align-items: center;
    justify-content: center;
    gap: 12px;
    color: var(--muted);
  }
  main {
    min-width: 0;
  }
  :global(.cast-top) {
    position: fixed;
    top: calc(8px + env(safe-area-inset-top, 0px));
    right: 12px;
    z-index: 30;
    background: color-mix(in srgb, var(--bg) 70%, transparent);
    backdrop-filter: blur(10px);
    border: 1px solid var(--line);
  }
  main:focus {
    outline: none;
  }
  .shell {
    min-height: 100dvh;
    padding-bottom: calc(var(--nav-h) + var(--safe-b) + 16px);
  }
  .shell.with-bar {
    padding-bottom: calc(var(--nav-h) + var(--bar-h) + var(--safe-b) + 24px);
  }
  nav {
    position: fixed;
    left: 0;
    right: 0;
    bottom: 0;
    height: calc(var(--nav-h) + var(--safe-b));
    padding-bottom: var(--safe-b);
    display: flex;
    background: color-mix(in srgb, var(--bg) 94%, transparent);
    backdrop-filter: blur(14px);
    border-top: 1px solid var(--line);
    z-index: 40;
  }
  .nav-link {
    flex: 1;
    display: flex;
    flex-direction: column;
    align-items: center;
    justify-content: center;
    gap: 3px;
    position: relative;
    min-width: 0;
    transition:
      color 150ms,
      background-color 150ms;
    font-size: var(--fs-sm);
    font-weight: 600;
    color: var(--muted);
  }
  .nav-link.active {
    color: var(--accent);
  }
  .nav-icon {
    display: grid;
    place-items: center;
    width: 40px;
    height: 28px;
    border-radius: var(--radius-control);
  }
  .nav-link.active .nav-icon {
    background: var(--accent-soft);
  }
  .nav-icon {
    position: relative;
  }
  .nav-badge {
    position: absolute;
    top: -3px;
    right: -2px;
    min-width: 16px;
    height: 16px;
    padding: 0 4px;
    border-radius: var(--radius-sm);
    background: var(--accent);
    color: var(--accent-ink);
    font-size: var(--fs-xs);
    font-weight: 700;
    line-height: 16px;
    text-align: center;
    font-variant-numeric: tabular-nums;
  }
  .nav-link:focus-visible {
    outline: 2px solid var(--accent);
    outline-offset: -4px;
  }
  .nav-link:active {
    background: var(--surface-2);
  }
  .nav-indicator {
    display: none;
  }
  @media (hover: hover) {
    .nav-link:hover {
      color: var(--text);
      background: var(--surface-2);
    }
    .nav-link.active:hover {
      color: var(--accent);
      background: var(--accent-soft);
    }
  }
  .brand {
    display: none;
  }
  .cast-tap {
    position: fixed;
    inset: 0;
    z-index: 80;
    display: flex;
    align-items: center;
    justify-content: center;
    gap: 14px;
    padding: 24px;
    background: rgb(0 0 0 / 0.55);
    color: var(--text);
    text-align: left;
  }
  .cast-tap span {
    display: grid;
    gap: 2px;
  }
  .cast-tap small {
    color: var(--muted);
  }
  .toasts {
    position: fixed;
    left: 50%;
    transform: translateX(-50%);
    bottom: calc(var(--nav-h) + var(--safe-b) + 16px);
    display: flex;
    flex-direction: column;
    align-items: center;
    gap: 8px;
    z-index: 100;
    width: min(calc(100% - 32px), 420px);
    pointer-events: none;
  }
  .toasts.with-bar {
    bottom: calc(var(--nav-h) + var(--bar-h) + var(--safe-b) + 16px);
  }
  .toast {
    position: relative;
    display: flex;
    align-items: center;
    gap: 12px;
    width: 100%;
    min-height: 60px;
    padding: 8px 8px 8px 12px;
    overflow: hidden;
    border: 1px solid var(--line);
    border-radius: var(--radius);
    background: var(--surface-2);
    box-shadow: 0 12px 32px rgb(0 0 0 / 0.5);
    pointer-events: auto;
    animation: toast-in 220ms cubic-bezier(0.16, 1, 0.3, 1) both;
  }
  .toast-icon {
    display: grid;
    flex: none;
    place-items: center;
    width: 36px;
    height: 36px;
    border-radius: var(--radius-sm);
    background: var(--accent-soft);
    color: var(--accent);
  }
  .toast.error .toast-icon {
    background: color-mix(in srgb, var(--danger) 14%, transparent);
    color: var(--danger);
  }
  .toast-body {
    display: grid;
    flex: 1;
    gap: 2px;
    min-width: 0;
    padding: 2px 0;
  }
  .toast-text,
  .toast-detail {
    margin: 0;
    overflow-wrap: anywhere;
  }
  .toast-text {
    color: var(--text);
    font-size: var(--fs-body);
    font-weight: 600;
    line-height: 20px;
  }
  .toast-detail {
    display: -webkit-box;
    overflow: hidden;
    color: var(--muted);
    font-size: var(--fs-body-sm);
    line-height: 18px;
    -webkit-line-clamp: 2;
    line-clamp: 2;
    -webkit-box-orient: vertical;
  }
  .toast-action {
    display: grid;
    flex: none;
    place-items: center;
    min-width: 44px;
    height: 44px;
    padding: 0 12px;
    border: 0;
    border-radius: var(--radius-control);
    background: var(--accent-soft);
    color: var(--accent);
    font: inherit;
    font-size: var(--fs-body-sm);
    font-weight: 600;
    cursor: pointer;
    transition: background-color 150ms;
  }
  .toast-action:hover {
    background: color-mix(in srgb, var(--accent) 24%, transparent);
  }
  .toast-action:focus-visible {
    outline: 2px solid var(--accent);
    outline-offset: 2px;
  }
  .toast-dismiss {
    display: grid;
    flex: none;
    place-items: center;
    width: 44px;
    height: 44px;
    padding: 0;
    border: 0;
    border-radius: var(--radius-control);
    background: transparent;
    color: var(--muted);
    cursor: pointer;
    transition:
      background-color 150ms,
      color 150ms;
  }
  .toast-dismiss:hover {
    background: var(--surface-3);
    color: var(--text);
  }
  .toast-dismiss:active {
    background: color-mix(in srgb, var(--text) 16%, var(--surface-2));
  }
  .toast-dismiss:focus-visible {
    outline: 2px solid var(--accent);
    outline-offset: 2px;
  }
  /* Counts down how long the toast has left; holding the pointer or focus on it stops the bar and the timer. */
  .toast-timer {
    position: absolute;
    inset: auto 0 0 0;
    height: 2px;
    background: var(--accent);
    opacity: 0.7;
    transform-origin: left;
    animation: toast-timer var(--toast-ms, 3000ms) linear both;
  }
  .toast.error .toast-timer {
    background: var(--danger);
  }
  .toast.held .toast-timer {
    animation-play-state: paused;
  }
  @keyframes toast-timer {
    from {
      transform: scaleX(1);
    }
    to {
      transform: scaleX(0);
    }
  }
  @keyframes toast-in {
    from {
      opacity: 0;
      transform: translateY(8px);
    }
    to {
      opacity: 1;
      transform: translateY(0);
    }
  }
  @media (prefers-reduced-motion: reduce) {
    .toast {
      animation: none;
    }
    .toast-timer {
      display: none;
    }
    .nav-link {
      transition: none;
    }
  }
  @media (min-width: 900px) {
    .shell,
    .shell.with-bar {
      padding: 0 0 calc(var(--bar-h) + 32px) var(--rail-w);
    }
    nav {
      top: 0;
      right: auto;
      width: var(--rail-w);
      height: auto;
      flex-direction: column;
      justify-content: flex-start;
      gap: 8px;
      padding: 24px 12px 16px;
      overflow-y: auto;
      background: var(--surface);
      backdrop-filter: none;
      border-top: 0;
      border-right: 1px solid var(--line);
    }
    .nav-link {
      flex: 0 0 52px;
      flex-direction: row;
      justify-content: flex-start;
      gap: 12px;
      padding: 0 14px;
      margin: 0;
      border-radius: var(--radius-control);
      font-size: var(--fs-body);
    }
    .nav-link.active {
      background: var(--accent-soft);
    }
    .nav-icon {
      width: 24px;
      height: 24px;
      flex: none;
    }
    .nav-link.active .nav-icon {
      background: transparent;
    }
    .nav-indicator {
      display: block;
      width: 5px;
      height: 5px;
      margin-left: auto;
      border-radius: 50%;
      background: currentColor;
      visibility: hidden;
    }
    .nav-link.active .nav-indicator {
      visibility: visible;
    }
    .nav-settings {
      margin-top: auto;
    }
    .nav-settings::before {
      content: "";
      position: absolute;
      top: -12px;
      left: 14px;
      right: 14px;
      height: 1px;
      background: var(--line);
    }
    .nav-link:nth-last-child(2) {
      margin-bottom: 32px;
    }
    .brand {
      display: flex;
      align-items: center;
      gap: 11px;
      padding: 4px 12px 28px;
      flex-shrink: 0;
      color: inherit;
      text-decoration: none;
      border-radius: var(--radius-sm);
    }
    .brand:focus-visible {
      outline: 2px solid var(--accent);
      outline-offset: 2px;
    }
    .brand-icon {
      display: grid;
      place-items: center;
      width: 36px;
      height: 40px;
      color: var(--brand);
    }
    .brand-name {
      font-size: var(--fs-body-lg);
      font-weight: 700;
      letter-spacing: -0.025em;
      line-height: 1.4;
    }
    .brand-name > span {
      display: block;
      color: var(--muted);
      font-size: var(--fs-xs);
      font-weight: 500;
      letter-spacing: 0.04em;
    }
    .toasts {
      bottom: 24px;
    }
    .toasts.with-bar {
      bottom: calc(var(--bar-h) + 24px);
    }
  }
</style>
