<script lang="ts">
  import SourceProfiles from "#lib/components/SourceProfiles.svelte";
  import { sourceProfileChanges } from "#lib/settings/profile";
  import { profileDraft } from "#lib/settings/store.svelte";
  import { onDestroy } from "svelte";
  import SettingsPage from "../ui/SettingsPage.svelte";

  onDestroy(() => {
    const { value, base } = profileDraft;
    // Nothing was edited, so there is nothing to come back to.
    if (value && (!base || !sourceProfileChanges(value, base))) profileDraft.value = null;
  });
</script>

<SettingsPage
  id="priority"
  intro="Which sources and qualities play first, on every device that uses this server."
>
  {#snippet server(s)}
    <SourceProfiles settings={s} bind:draft={profileDraft.value} bind:base={profileDraft.base} />
  {/snippet}
</SettingsPage>
