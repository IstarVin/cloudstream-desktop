<script lang="ts">
  import SourceProfiles from "#lib/components/SourceProfiles.svelte";
  import { profileDraft } from "#lib/settings/store.svelte";
  import { sources } from "#lib/sources.svelte";
  import SettingsPage from "../ui/SettingsPage.svelte";
</script>

<SettingsPage
  id="priority"
  intro="Which sources and qualities play first, on every device that uses this server."
>
  {#snippet server(s)}
    <!-- The sources of the episode looked at last are the ones most likely looked for here. -->
    <SourceProfiles
      settings={s}
      knownSources={sources.links.map((l) => l.source)}
      bind:draft={profileDraft.value}
      bind:base={profileDraft.base}
    />
  {/snippet}
</SettingsPage>
