<script lang="ts">
  import { useSettings } from "#lib/settings/store.svelte";
  import Notice from "./Notice.svelte";

  // Something the server didn't answer for.
  let { what }: { what: string } = $props();

  const store = useSettings();
</script>

<Notice tone="danger">
  <p>Couldn't load {what}. Check that the server is running.</p>
  {#snippet action()}<button class="btn" onclick={store.retry}>Try again</button>{/snippet}
</Notice>
