<script lang="ts">
  import { goto } from "$app/navigation";
  import { page } from "$app/state";
  import GeneralPage from "#lib/components/settings/pages/GeneralPage.svelte";
  import { pageForOldTab, settingsHref } from "#lib/settings/pages";
  import { useSettings } from "#lib/settings/store.svelte";
  import { onMount } from "svelte";

  // The layout shows the list; with room beside it, the first page is already open.
  const store = useSettings();

  onMount(() => {
    const moved = pageForOldTab(page.url.hash);
    if (moved) void goto(settingsHref(moved), { replace: true });
  });
</script>

<svelte:head><title>Settings · Cloudstream</title></svelte:head>

{#if store.wide}<GeneralPage />{/if}
