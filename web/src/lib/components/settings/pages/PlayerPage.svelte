<script lang="ts">
  import { prefs } from "#lib/player/prefs.svelte";
  import Group from "../ui/Group.svelte";
  import SelectRow from "../ui/SelectRow.svelte";
  import SettingsPage from "../ui/SettingsPage.svelte";
  import SwitchRow from "../ui/SwitchRow.svelte";
</script>

<SettingsPage id="player">
  <Group label="Seeking">
    <SelectRow
      label="Double-tap and arrow-key seek"
      value={prefs.value.seekStep}
      options={[5, 10, 15, 30].map((n) => ({ value: n, label: `${n} seconds` }))}
      onchange={(seekStep) => prefs.update({ seekStep })}
    />
    <SwitchRow
      label="Swipe sideways to seek"
      help="Drag across the video to move through it."
      checked={prefs.value.swipeSeek}
      onchange={(swipeSeek) => prefs.update({ swipeSeek })}
    />
    <SelectRow
      label="Full-width swipe seeks"
      help="Shorter swipes move less."
      value={prefs.value.swipeSeekSpan}
      options={[
        { value: 30, label: "30 seconds" },
        { value: 60, label: "1 minute" },
        ...[2, 3, 5, 10, 15, 20].map((m) => ({ value: m * 60, label: `${m} minutes` })),
        { value: 0, label: "The whole video" },
      ]}
      disabled={!prefs.value.swipeSeek}
      onchange={(swipeSeekSpan) => prefs.update({ swipeSeekSpan })}
    />
  </Group>
  <Group label="While watching">
    <SelectRow
      label="Speed while holding the video"
      value={prefs.value.holdSpeed}
      options={[1.5, 2, 3].map((n) => ({ value: n, label: `${n}×` }))}
      onchange={(holdSpeed) => prefs.update({ holdSpeed })}
    />
    <SwitchRow
      label="Swipe up and down for volume and brightness"
      help="On touch screens: the right half changes volume, the left half brightness."
      checked={prefs.value.volumeGesture && prefs.value.brightnessGesture}
      onchange={(on) => prefs.update({ volumeGesture: on, brightnessGesture: on })}
    />
    <SwitchRow
      label="Picture-in-picture when you leave the tab"
      help="Keeps the video playing in a small window, where the browser supports it."
      checked={prefs.value.autoPip}
      onchange={(autoPip) => prefs.update({ autoPip })}
    />
  </Group>
</SettingsPage>
