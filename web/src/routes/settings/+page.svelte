<script lang="ts">
  import { page } from "$app/state";
  import { api } from "#lib/api";
  import BrowserSection from "#lib/components/settings/BrowserSection.svelte";
  import ContentSection from "#lib/components/settings/ContentSection.svelte";
  import DevicesSection from "#lib/components/settings/DevicesSection.svelte";
  import DownloadsSection from "#lib/components/settings/DownloadsSection.svelte";
  import PlaybackSection from "#lib/components/settings/PlaybackSection.svelte";
  import PluginsSection from "#lib/components/settings/PluginsSection.svelte";
  import PrioritySection from "#lib/components/settings/PrioritySection.svelte";
  import { toasts } from "#lib/toast.svelte";
  import type { Settings } from "#lib/types";
  import {
    Check,
    Download,
    Globe,
    Layers,
    ListOrdered,
    Play,
    Shield,
    Smartphone,
  } from "@lucide/svelte";
  import { createQuery, useQueryClient } from "@tanstack/svelte-query";

  const client = useQueryClient();
  const settings = createQuery(() => ({
    queryKey: ["settings"],
    queryFn: api.settings,
  }));
  const status = createQuery(() => ({
    queryKey: ["status"],
    queryFn: api.status,
    refetchInterval: 3000,
  }));
  const browser = createQuery(() => ({
    queryKey: ["browser"],
    queryFn: api.browser,
    refetchInterval: 5000,
  }));
  const categories = [
    { id: "playback", label: "Playback", icon: Play },
    { id: "priority", label: "Source priority", icon: ListOrdered },
    { id: "content", label: "Content", icon: Shield },
    { id: "downloads", label: "Downloads", icon: Download },
    { id: "browser", label: "Browser", icon: Globe },
    { id: "plugins", label: "Plugins", icon: Layers },
    { id: "devices", label: "Account & devices", icon: Smartphone },
  ];
  const activeCategory = $derived(
    categories.find((category) => `#settings-${category.id}` === page.url.hash)?.id ?? "playback",
  );
  let pendingSaves = $state(0);
  let saveState = $state<"idle" | "saved" | "error">("idle");
  let saveFailed = false;
  async function save(patch: Partial<Settings>) {
    if (!pendingSaves) saveFailed = false;
    pendingSaves += 1;
    saveState = "idle";
    try {
      const s = await api.saveSettings(patch);
      client.setQueryData(["settings"], s);
      // Visibility settings change what every list shows.
      if ("enabled_plugins" in patch) client.invalidateQueries();
    } catch (e) {
      saveFailed = true;
      toasts.error(e);
    } finally {
      pendingSaves -= 1;
      if (!pendingSaves) saveState = saveFailed ? "error" : "saved";
    }
  }
</script>

<svelte:head><title>Settings · Cloudstream</title></svelte:head>

<div class="page settings-page">
  <header class="settings-heading">
    <div>
      <h1 class="page-title">Settings</h1>
      <p>Make Cloudstream work your way.</p>
    </div>
    {#if activeCategory !== "priority" && activeCategory !== "devices"}
      <p class={["save-status", { failed: saveState === "error" }]} role="status">
        {#if pendingSaves}<span class="spinner"></span> Saving…
        {:else if saveState === "error"}Could not save. Try again.
        {:else if saveState === "saved"}<Check size={15} aria-hidden="true" /> Changes saved
        {:else}Changes save automatically{/if}
      </p>
    {/if}
  </header>

  <div class="settings-layout">
    <nav class="settings-nav" aria-label="Settings categories">
      {#each categories as category (category.id)}
        <a
          href="#settings-{category.id}"
          data-sveltekit-reset="false"
          class={{ selected: activeCategory === category.id }}
          aria-current={activeCategory === category.id ? "location" : undefined}
        >
          <category.icon size={18} strokeWidth={1.8} aria-hidden="true" />
          <span>{category.label}</span>
        </a>
      {/each}
    </nav>
    <div class="settings-content">
      {#if settings.isPending}
        <div class="loading-settings" role="status">
          <span class="sr-only">Loading settings…</span>
          <div></div>
          <div></div>
          <div></div>
        </div>
      {:else if settings.isError}
        <div class="load-error" role="alert">
          <h2>Could not load settings</h2>
          <p>Check your connection to the desktop and try again.</p>
          <button class="btn" onclick={() => settings.refetch()}>Try again</button>
        </div>
      {/if}

      <DevicesSection hidden={activeCategory !== "devices"} />

      {#if settings.data}
        <PlaybackSection
          settings={settings.data}
          hidden={activeCategory !== "playback"}
          {save}
          loopback={status.data?.loopback}
        />
        <PrioritySection settings={settings.data} hidden={activeCategory !== "priority"} />
        <ContentSection settings={settings.data} hidden={activeCategory !== "content"} />
        <DownloadsSection
          settings={settings.data}
          hidden={activeCategory !== "downloads"}
          {save}
          tools={status.data?.downloads}
        />
      {/if}

      {#if activeCategory === "browser" && browser.isPending}
        <p class="muted" role="status">Loading browser status…</p>
      {:else if activeCategory === "browser" && browser.isError}
        <div class="load-error" role="alert">
          <h2>Could not load browser status</h2>
          <p>Check your connection and try again.</p>
          <button class="btn" onclick={() => browser.refetch()}>Try again</button>
        </div>
      {/if}
      {#if settings.data && browser.data}
        <BrowserSection
          settings={settings.data}
          browser={browser.data}
          hidden={activeCategory !== "browser"}
          {save}
        />
      {/if}

      <PluginsSection
        settings={settings.data}
        status={status.data}
        hidden={activeCategory !== "plugins"}
        {save}
      />
    </div>
  </div>
</div>

<style>
  .settings-page {
    max-width: 1220px;
  }
  .settings-heading {
    display: flex;
    justify-content: space-between;
    align-items: center;
    gap: 16px;
    margin-bottom: 36px;
  }
  .settings-heading .page-title {
    font-size: 30px;
    margin: 0 0 8px;
  }
  .settings-heading p {
    margin: 0;
    color: var(--muted);
    font-size: 14px;
  }
  .settings-heading .save-status {
    display: flex;
    align-items: center;
    gap: 7px;
    font-size: 12px;
  }
  .save-status .spinner {
    width: 14px;
    height: 14px;
  }
  .settings-heading .save-status.failed {
    color: var(--danger);
  }
  .settings-layout {
    display: grid;
    grid-template-columns: 180px minmax(0, 1fr);
    gap: 36px;
    align-items: start;
  }
  .settings-nav {
    position: sticky;
    top: 32px;
    display: flex;
    flex-direction: column;
    gap: 4px;
  }
  .settings-nav a {
    display: flex;
    align-items: center;
    gap: 11px;
    min-height: 44px;
    padding: 10px 12px;
    border-radius: var(--radius-sm);
    color: var(--muted);
    font-size: 14px;
    font-weight: 500;
    white-space: nowrap;
  }
  .settings-nav a:hover {
    color: var(--text);
    background: var(--surface);
  }
  .settings-nav a.selected {
    color: var(--accent);
    background: var(--accent-soft);
  }
  .settings-content {
    min-width: 0;
  }
  /* Shared by every section component. */
  .settings-content > :global(section) {
    display: flex;
    flex-direction: column;
    gap: 20px;
    min-width: 0;
  }
  .settings-content > :global(section[hidden]) {
    display: none;
  }
  h2,
  .settings-content :global(section h2) {
    font-size: 22px;
    font-weight: 650;
  }
  .settings-content :global(.section-heading) {
    padding-bottom: 20px;
    border-bottom: 1px solid var(--line);
  }
  .settings-content :global(.section-heading p) {
    margin: 8px 0 0;
    color: var(--muted);
    font-size: 14px;
    max-width: 65ch;
  }
  .loading-settings {
    display: grid;
    gap: 20px;
  }
  .loading-settings div {
    height: 80px;
    border-radius: var(--radius-sm);
    background: var(--surface);
  }
  .loading-settings div:first-child {
    height: 64px;
    width: 70%;
  }
  .load-error {
    padding: 24px;
    border: 1px solid var(--line);
    border-radius: var(--radius);
  }
  .load-error p {
    color: var(--muted);
  }
  @media (max-width: 1199px) {
    .settings-layout {
      grid-template-columns: 155px minmax(0, 1fr);
      gap: 24px;
    }
  }
  @media (max-width: 699px) {
    .settings-heading {
      flex-direction: column;
      align-items: flex-start;
      gap: 12px;
      margin-bottom: 24px;
    }
    .settings-layout {
      display: block;
    }
    .settings-nav {
      position: static;
      flex-direction: row;
      overflow-x: auto;
      margin: 0 -20px 28px;
      padding: 0 20px 12px;
      gap: 6px;
    }
    .settings-nav a {
      flex-shrink: 0;
    }
    .settings-nav a:not(.selected) {
      background: var(--surface);
    }
    .settings-content {
      padding-bottom: 24px;
    }
    h2,
    .settings-content :global(section h2) {
      font-size: 21px;
    }
  }
  @media (max-width: 359px) {
    .settings-nav {
      margin-inline: -16px;
      padding-inline: 16px;
    }
  }
</style>
