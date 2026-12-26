<script lang="ts">
  import { afterNavigate } from "$app/navigation";
  import { page } from "$app/state";
  import SettingsNav from "#lib/components/settings/SettingsNav.svelte";
  import { SETTINGS_PAGES } from "#lib/settings/pages";
  import { setSettings, SettingsStore } from "#lib/settings/store.svelte";
  import type { LayoutProps } from "./$types";

  let { children }: LayoutProps = $props();

  const store = setSettings(new SettingsStore());
  afterNavigate(({ from, to, type }) => {
    store.opened(from?.url, to?.url, type);
    // The sidebar's links leave focus where it is, and the scroll position with it; a page still starts at its top.
    if (store.wide && type === "link" && from?.url.pathname !== to?.url.pathname) scrollTo(0, 0);
  });

  const index = $derived(!page.params.page);
  const selected = $derived(
    SETTINGS_PAGES.find((p) => p.id === page.params.page)?.id ?? SETTINGS_PAGES[0].id,
  );
</script>

<div class={["page", { wide: store.wide, opened: !store.wide && !index }]}>
  {#if store.wide || index}
    <div class="list">
      <h1 class="page-title">Settings</h1>
      <SettingsNav selected={store.wide ? selected : undefined} />
    </div>
  {/if}
  {@render children()}
</div>

<style>
  .list {
    max-width: 720px;
    margin-inline: auto;
  }
  .opened {
    /* The page's own sticky heading sits level with the cast button. */
    padding-top: 0;
  }
  .wide {
    display: grid;
    /* As wide as a page gets, so that the list and the page are centered together. */
    grid-template-columns: 272px minmax(0, 720px);
    justify-content: center;
    gap: 48px;
    align-items: start;
  }
  .wide .list {
    position: sticky;
    top: 0;
    width: 272px;
    max-height: 100dvh;
    margin: calc(-20px - var(--nav-top)) 0 0 -12px;
    padding: calc(var(--nav-top) + 20px) 0 24px;
    overflow-y: auto;
  }
  .wide .page-title {
    margin-bottom: 20px;
    padding-left: 12px;
  }
</style>
