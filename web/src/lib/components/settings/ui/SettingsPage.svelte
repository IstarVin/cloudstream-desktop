<script lang="ts">
  import { keepFocus } from "#lib/settings/keep-focus";
  import { SETTINGS_PAGES, type SettingsPageId, type SettingsScope } from "#lib/settings/pages";
  import { useSettings } from "#lib/settings/store.svelte";
  import type { Settings } from "#lib/types";
  import { ArrowLeft, Check } from "@lucide/svelte";
  import type { Snippet } from "svelte";
  import { setGroupHeading } from "./heading";
  import RetryNotice from "./RetryNotice.svelte";

  // One settings page: its heading (with Back when the list isn't beside it), who it applies to, and its groups.
  let {
    id,
    title,
    intro,
    back,
    children,
    server,
  }: {
    id: SettingsPageId;
    /** For a page inside a page, such as one repository's plugins. */
    title?: string;
    /** Replaces the line about who the page applies to. */
    intro?: string;
    back?: { href: string; label: string };
    children?: Snippet;
    /** Groups that need the server's settings; a placeholder shows until they load. */
    server?: Snippet<[Settings]>;
  } = $props();

  const store = useSettings();
  setGroupHeading(() => (store.wide ? "h3" : "h2"));
  const page = $derived(SETTINGS_PAGES.find((p) => p.id === id)!);
  const heading = $derived(title ?? page.title);
  const up = $derived(back ?? (store.wide ? null : { href: "/settings", label: "Settings" }));
  const SCOPES: Record<SettingsScope, string> = {
    browser: "Saved in this browser only.",
    server: "Applies to every device that uses this server.",
    account: "Devices that can use this server.",
  };
</script>

<svelte:head><title>{heading} · Settings · Cloudstream</title></svelte:head>

<div class={["page-pane", { wide: store.wide }]}>
  <header>
    {#if up}
      <a
        class="back"
        href={up.href}
        aria-label="Back to {up.label}"
        onclick={(e) => store.back(e, up.href)}
        ><ArrowLeft size={22} strokeWidth={1.8} aria-hidden="true" /></a
      >
    {/if}
    <svelte:element this={store.wide ? "h2" : "h1"} class="title">{heading}</svelte:element>
    <p class="save-state" role="status">
      {#if store.saveState === "saving"}<span class="saving">Saving…</span>
      {:else if store.saveState === "saved"}<Check size={15} strokeWidth={2.2} aria-hidden="true" /> Saved{/if}
    </p>
  </header>
  <p class="intro">{intro ?? SCOPES[page.scope]}</p>

  <div class="groups" {@attach keepFocus}>
    {@render children?.()}
    {#if server}
      {#if store.settings.data}
        {@render server(store.settings.data)}
      {:else if store.settings.isError}
        <RetryNotice what="these settings" />
      {:else}
        <div class="placeholder" role="status">
          <span class="sr-only">Loading settings…</span>
          {#each Array(4) as _, i (i)}<div></div>{/each}
        </div>
      {/if}
    {/if}
  </div>
</div>

<style>
  .page-pane {
    max-width: 720px;
    margin-inline: auto;
  }
  .page-pane.wide {
    margin-inline: 0;
  }
  header {
    position: sticky;
    top: 0;
    z-index: 6;
    display: flex;
    align-items: center;
    gap: 4px;
    min-height: calc(var(--nav-top) + 60px);
    padding-top: var(--nav-top);
    /* Room for the cast button in the corner of the screen. */
    padding-right: 48px;
    background: var(--bg);
  }
  /* What takes the focus stops below the heading. */
  :global(html:has(.page-pane:not(.wide) > header)) {
    scroll-padding-top: calc(var(--nav-top) + 68px);
  }
  .wide header {
    position: static;
    min-height: 0;
    padding-top: 0;
    padding-right: 0;
  }
  .back {
    display: grid;
    flex: none;
    place-items: center;
    width: 44px;
    height: 44px;
    margin-left: -11px;
    border-radius: var(--radius-control);
  }
  .back:hover {
    background: var(--surface-2);
  }
  .title {
    min-width: 0;
    font-size: var(--fs-title-lg);
    font-weight: 700;
    line-height: 1.2;
    overflow-wrap: anywhere;
    text-wrap: balance;
  }
  .wide .title {
    font-size: var(--fs-title-lg);
    line-height: 44px;
  }
  .save-state {
    display: flex;
    flex: none;
    align-items: center;
    gap: 6px;
    margin: 0 0 0 auto;
    color: var(--muted);
    font-size: var(--fs-body-sm);
  }
  .saving {
    /* Most saves are over before this shows. */
    animation: appear 1ms 400ms both;
  }
  @keyframes appear {
    from {
      opacity: 0;
    }
  }
  .intro {
    margin: 0 0 24px;
    color: var(--muted);
    font-size: var(--fs-body);
  }
  .groups {
    display: grid;
    gap: 28px;
    min-width: 0;
  }
  .placeholder {
    display: grid;
    gap: 2px;
  }
  .placeholder div {
    height: 64px;
    border-radius: var(--radius-xs);
    background: var(--surface);
  }
  .placeholder div:first-of-type {
    border-radius: var(--radius) var(--radius) var(--radius-xs) var(--radius-xs);
  }
  .placeholder div:last-of-type {
    border-radius: var(--radius-xs) var(--radius-xs) var(--radius) var(--radius);
  }
</style>
