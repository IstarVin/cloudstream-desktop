<script lang="ts">
  import AutoplayPage from "#lib/components/settings/pages/AutoplayPage.svelte";
  import BrowserPage from "#lib/components/settings/pages/BrowserPage.svelte";
  import DesktopPlayerPage from "#lib/components/settings/pages/DesktopPlayerPage.svelte";
  import DevicesPage from "#lib/components/settings/pages/DevicesPage.svelte";
  import DownloadsPage from "#lib/components/settings/pages/DownloadsPage.svelte";
  import GeneralPage from "#lib/components/settings/pages/GeneralPage.svelte";
  import LocalPage from "#lib/components/settings/pages/LocalPage.svelte";
  import PlayerPage from "#lib/components/settings/pages/PlayerPage.svelte";
  import PluginsPage from "#lib/components/settings/pages/PluginsPage.svelte";
  import PriorityPage from "#lib/components/settings/pages/PriorityPage.svelte";
  import SubtitlesPage from "#lib/components/settings/pages/SubtitlesPage.svelte";
  import SyncPage from "#lib/components/settings/pages/SyncPage.svelte";
  import { SETTINGS_PAGES, type SettingsPageId } from "#lib/settings/pages";
  import type { Component } from "svelte";
  import type { PageProps } from "./$types";

  let { params }: PageProps = $props();

  const pages: Record<SettingsPageId, Component> = {
    general: GeneralPage,
    player: PlayerPage,
    subtitles: SubtitlesPage,
    plugins: PluginsPage,
    local: LocalPage,
    autoplay: AutoplayPage,
    priority: PriorityPage,
    downloads: DownloadsPage,
    "desktop-player": DesktopPlayerPage,
    browser: BrowserPage,
    sync: SyncPage,
    devices: DevicesPage,
  };
  const known = $derived(SETTINGS_PAGES.find((p) => p.id === params.page));
  const Page = $derived(known ? pages[known.id] : null);
</script>

{#if Page}
  <Page />
{:else}
  <div class="empty">
    <h1>There is no such settings page</h1>
    <p>It may have moved. Every setting is in the list.</p>
    <a class="btn" href="/settings">Open settings</a>
  </div>
{/if}

<style>
  h1 {
    color: var(--text);
    font-size: var(--fs-title-lg);
  }
</style>
