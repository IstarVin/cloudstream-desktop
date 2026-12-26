<script lang="ts">
  import { cast } from "#lib/cast.svelte";
  import { content } from "#lib/nsfw.svelte";
  import { searchState } from "#lib/search-state.svelte";
  import { useSettings } from "#lib/settings/store.svelte";
  import { useQueryClient } from "@tanstack/svelte-query";
  import Group from "../ui/Group.svelte";
  import LinkRow from "../ui/LinkRow.svelte";
  import SettingsPage from "../ui/SettingsPage.svelte";
  import SwitchRow from "../ui/SwitchRow.svelte";
  import TextRow from "../ui/TextRow.svelte";

  const store = useSettings();
  const client = useQueryClient();
</script>

<SettingsPage id="general">
  <Group label="Casting">
    <TextRow
      label="Name of this device"
      help="Your other devices show it when they pick where to play."
      maxlength={60}
      value={cast.name}
      onchange={(name) => cast.rename(name)}
    />
    <SwitchRow
      label="Allow casting to this browser"
      help="Your other devices can play videos here, and control them, while this tab is open."
      checked={cast.receiver}
      onchange={(on) => cast.setReceiver(on)}
    />
  </Group>
  <Group label="Content">
    <SwitchRow
      label="Show NSFW providers"
      help="When off, they are left out of Home, search and the plugin list here. NSFW titles are never added to history."
      checked={content.showNsfw ?? store.settings.data?.show_nsfw ?? false}
      onchange={(on) => {
        content.setShowNsfw(on);
        searchState.reset();
        void client.invalidateQueries();
      }}
    />
  </Group>
  <!-- The build puts these files there. -->
  <Group label="Licenses">
    <LinkRow external href="/licenses/NOTICE.txt" label="License" />
    <LinkRow external href="/licenses/third-party.txt" label="Libraries on the server" />
    <LinkRow external href="/licenses/web.txt" label="Libraries in this web app" />
  </Group>
</SettingsPage>
