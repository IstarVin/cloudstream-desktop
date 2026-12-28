<script lang="ts">
  import { autoPlayPriority } from "#lib/player/rules";
  import { useSettings } from "#lib/settings/store.svelte";
  import type { SkipMode } from "#lib/types";
  import Group from "../ui/Group.svelte";
  import SelectRow from "../ui/SelectRow.svelte";
  import SettingsPage from "../ui/SettingsPage.svelte";
  import SwitchRow from "../ui/SwitchRow.svelte";

  const store = useSettings();
  const skipModes: { value: SkipMode; label: string }[] = [
    { value: "prompt", label: "Offer a Skip button" },
    { value: "auto", label: "Skip automatically" },
    { value: "off", label: "Off" },
  ];
</script>

<SettingsPage id="autoplay">
  {#snippet server(s)}
    <Group label="Auto-play">
      <SwitchRow
        label="Play the best link automatically"
        help="Starts as soon as a link reaches the auto-play score of your source profile, now {autoPlayPriority(
          s.source_profiles.find((p) => p.id === s.source_profile),
        )}. The rest keep loading in the background."
        checked={s.autoplay_best}
        onchange={(autoplay_best) => store.save({ autoplay_best })}
      />
      <SwitchRow
        label="Play the next episode automatically"
        checked={s.autoplay_next}
        onchange={(autoplay_next) => store.save({ autoplay_next })}
      />
    </Group>
    <Group
      label="Skipping"
      note="Times come from AniSkip, for titles whose provider gives a MyAnimeList or AniList id. They also show as chapters in mpv."
    >
      <SelectRow
        label="Anime openings and endings"
        value={s.skip_segments}
        options={skipModes}
        onchange={(skip_segments) => store.save({ skip_segments })}
      />
    </Group>
  {/snippet}
</SettingsPage>
