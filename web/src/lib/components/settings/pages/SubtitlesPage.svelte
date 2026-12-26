<script lang="ts">
  import { prefs } from "#lib/player/prefs.svelte";
  import Group from "../ui/Group.svelte";
  import Row from "../ui/Row.svelte";
  import SettingsPage from "../ui/SettingsPage.svelte";
  import SwitchRow from "../ui/SwitchRow.svelte";

  const SIZES = [0.75, 0.9, 1, 1.15, 1.3, 1.5];
  const id = $props.id();
  const percent = (scale: number) => `${Math.round(scale * 100)}%`;
  /** The nearest step, in case an older version stored a size in between. */
  const step = $derived(
    SIZES.reduce(
      (best, size, i) =>
        Math.abs(size - prefs.value.subtitleScale) <
        Math.abs(SIZES[best] - prefs.value.subtitleScale)
          ? i
          : best,
      0,
    ),
  );
</script>

<SettingsPage id="subtitles">
  <div class="screen" aria-hidden="true" style:--scale={prefs.value.subtitleScale}>
    <span class={["cue", { boxed: prefs.value.subtitleBackground }]}
      >This is how subtitles will look.</span
    >
  </div>
  <Group note="Subtitles that bring their own styling (ASS) keep it.">
    <Row label="Text size" labelId="{id}-size" stacked>
      <span class="slider">
        <input
          type="range"
          min="0"
          max={SIZES.length - 1}
          step="1"
          value={step}
          style:--fill="{(step / (SIZES.length - 1)) * 100}%"
          aria-labelledby="{id}-size"
          aria-valuetext={percent(prefs.value.subtitleScale)}
          oninput={(e) => prefs.update({ subtitleScale: SIZES[Number(e.currentTarget.value)] })}
        />
        <output>{percent(prefs.value.subtitleScale)}</output>
      </span>
    </Row>
    <SwitchRow
      label="Dark box behind the text"
      help="Instead of an outline around the letters."
      checked={prefs.value.subtitleBackground}
      onchange={(subtitleBackground) => prefs.update({ subtitleBackground })}
    />
  </Group>
</SettingsPage>

<style>
  .screen {
    display: grid;
    align-items: end;
    justify-items: center;
    aspect-ratio: 16 / 5;
    padding: 5%;
    overflow: hidden;
    border-radius: var(--radius);
    /* From light to dark behind the text, so that an outline and a box both show. Android's has the same picture. */
    background: linear-gradient(107deg, #c3ccda, #2c313d);
    container-type: inline-size;
  }
  /* Matches WebPlayer's `.subs`. */
  .cue {
    padding: 0 0.2em;
    color: #fff;
    font-size: calc(var(--scale) * max(15px, 2.6cqw));
    font-weight: 600;
    line-height: 1.25;
    text-align: center;
    text-shadow:
      0 0 3px #000,
      0 0 3px #000,
      0 1px 2px #000,
      0 0 6px #000;
  }
  .cue.boxed {
    padding: 0.05em 0.35em;
    border-radius: var(--radius-xs);
    background: rgb(0 0 0 / 0.72);
    text-shadow: none;
  }
  .slider {
    display: flex;
    flex: 1;
    align-items: center;
    gap: 16px;
  }
  output {
    min-width: 5ch;
    font-size: var(--fs-body);
    font-variant-numeric: tabular-nums;
    text-align: right;
  }
  input {
    appearance: none;
    flex: 1;
    height: 44px;
    margin: 0;
    padding: 0;
    border: 0;
    background: none;
    cursor: pointer;
  }
  input::-webkit-slider-runnable-track {
    height: 4px;
    border-radius: 2px;
    background: linear-gradient(to right, var(--accent) var(--fill), var(--surface-3) var(--fill));
  }
  input::-moz-range-track {
    height: 4px;
    border-radius: 2px;
    background: var(--surface-3);
  }
  input::-moz-range-progress {
    height: 4px;
    border-radius: 2px;
    background: var(--accent);
  }
  input::-webkit-slider-thumb {
    appearance: none;
    width: 20px;
    height: 20px;
    margin-top: -8px;
    border-radius: 50%;
    background: var(--accent);
  }
  input::-moz-range-thumb {
    width: 20px;
    height: 20px;
    border: 0;
    border-radius: 50%;
    background: var(--accent);
  }
</style>
