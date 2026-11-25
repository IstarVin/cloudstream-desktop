<script lang="ts">
  import { cast } from "#lib/cast.svelte";
  import { prefs } from "#lib/player/prefs.svelte";
  import type { Settings, SkipMode } from "#lib/types";
  import { ChevronDown } from "@lucide/svelte";

  let {
    settings: s,
    hidden,
    save,
    loopback,
  }: {
    settings: Settings;
    hidden: boolean;
    save: (patch: Partial<Settings>) => Promise<void>;
    /** Whether this client is on the server's own machine; `undefined` until the status loads. */
    loopback: boolean | undefined;
  } = $props();

  let mpvArgs = $derived(s.mpv_extra_args.join(" "));
</script>

<section {hidden} aria-labelledby="playback-heading">
  <div class="section-heading">
    <h2 id="playback-heading">Playback</h2>
    <p>Choose how streams start and what happens next.</p>
  </div>
  <h3>Casting</h3>
  <label class="setting-row">
    <span class="setting-copy"
      ><b>This device's name</b>
      <small class="muted">How it shows in other devices' Play on list.</small></span
    >
    <input
      type="text"
      maxlength="60"
      value={cast.name}
      onchange={(e) => cast.rename(e.currentTarget.value)}
    />
  </label>
  <label class="toggle">
    <span
      ><b>Allow casting to this browser</b><small
        >Other paired devices can play here, and control it, while this tab is open.</small
      ></span
    >
    <input
      type="checkbox"
      role="switch"
      checked={cast.receiver}
      onchange={(e) => cast.setReceiver(e.currentTarget.checked)}
    />
  </label>
  <details class="advanced">
    <summary>Browser player <ChevronDown size={17} aria-hidden="true" /></summary>
    <div class="advanced-fields">
      <label class="setting-row">
        <span class="setting-copy"><b>Double-tap and arrow-key seek</b></span>
        <select
          value={String(prefs.value.seekStep)}
          onchange={(e) => prefs.update({ seekStep: Number(e.currentTarget.value) })}
        >
          {#each [5, 10, 15, 30] as n (n)}<option value={String(n)}>{n} seconds</option>{/each}
        </select>
      </label>
      <label class="setting-row">
        <span class="setting-copy"><b>Speed while holding the video</b></span>
        <select
          value={String(prefs.value.holdSpeed)}
          onchange={(e) => prefs.update({ holdSpeed: Number(e.currentTarget.value) })}
        >
          {#each [1.5, 2, 3] as n (n)}<option value={String(n)}>{n}×</option>{/each}
        </select>
      </label>
      <label class="toggle">
        <span><b>Swipe sideways to seek</b><small>Drag across the video to scrub.</small></span>
        <input
          type="checkbox"
          role="switch"
          checked={prefs.value.swipeSeek}
          onchange={(e) => prefs.update({ swipeSeek: e.currentTarget.checked })}
        />
      </label>
      <label class="toggle">
        <span
          ><b>Swipe up and down for volume and brightness</b><small
            >Touch screens: right half for volume, left half for brightness.</small
          ></span
        >
        <input
          type="checkbox"
          role="switch"
          checked={prefs.value.volumeGesture && prefs.value.brightnessGesture}
          onchange={(e) =>
            prefs.update({
              volumeGesture: e.currentTarget.checked,
              brightnessGesture: e.currentTarget.checked,
            })}
        />
      </label>
      <label class="setting-row">
        <span class="setting-copy"><b>Subtitle size</b></span>
        <select
          value={String(prefs.value.subtitleScale)}
          onchange={(e) => prefs.update({ subtitleScale: Number(e.currentTarget.value) })}
        >
          {#each [0.75, 0.9, 1, 1.15, 1.3, 1.5] as n (n)}<option value={String(n)}
              >{Math.round(n * 100)}%</option
            >{/each}
        </select>
      </label>
      <label class="toggle">
        <span
          ><b>Subtitles on a dark box</b><small
            >Instead of an outline. ASS subtitles keep their own styling.</small
          ></span
        >
        <input
          type="checkbox"
          role="switch"
          checked={prefs.value.subtitleBackground}
          onchange={(e) => prefs.update({ subtitleBackground: e.currentTarget.checked })}
        />
      </label>
      <label class="toggle">
        <span
          ><b>Picture-in-picture when leaving the tab</b><small
            >Keeps the video playing in a small window, where the browser supports it.</small
          ></span
        >
        <input
          type="checkbox"
          role="switch"
          checked={prefs.value.autoPip}
          onchange={(e) => prefs.update({ autoPip: e.currentTarget.checked })}
        />
      </label>
    </div>
  </details>
  <h3>Auto-play</h3>
  <label class="toggle">
    <span
      ><b>Auto-play the best link</b><small
        >Starts as soon as a link has priority 10 or more; the rest keep loading in the background.</small
      ></span
    >
    <input
      type="checkbox"
      role="switch"
      checked={s.autoplay_best}
      onchange={(e) => save({ autoplay_best: e.currentTarget.checked })}
    />
  </label>
  <label class="toggle">
    <span><b>Play the next episode automatically</b></span>
    <input
      type="checkbox"
      role="switch"
      checked={s.autoplay_next}
      onchange={(e) => save({ autoplay_next: e.currentTarget.checked })}
    />
  </label>
  <h3>Episode segments</h3>
  <label class="setting-row">
    <span class="setting-copy"
      ><b>Skip anime openings and endings</b>
      <small class="muted"
        >Times come from AniSkip, for providers that give the MyAnimeList or AniList id. They also
        show as chapters in mpv.</small
      ></span
    >
    <select
      value={s.skip_segments}
      onchange={(e) => save({ skip_segments: e.currentTarget.value as SkipMode })}
    >
      <option value="prompt">Offer a Skip button</option>
      <option value="auto">Skip automatically</option>
      <option value="off">Off</option>
    </select>
  </label>
  <details class="advanced">
    <summary>Advanced playback <ChevronDown size={17} aria-hidden="true" /></summary>
    <div class="advanced-fields">
      <label class="toggle">
        <span
          ><b>Send every stream through the proxy</b><small
            >Only needed when a site rejects mpv's direct requests.</small
          ></span
        >
        <input
          type="checkbox"
          role="switch"
          checked={s.proxy_all}
          onchange={(e) => save({ proxy_all: e.currentTarget.checked })}
        />
      </label>
      <label class="stack">
        <b>Extra mpv options</b>
        <small class="muted"
          >Applied the next time mpv starts, e.g. <code>--profile=gpu-hq --fullscreen</code></small
        >
        {#if loopback === false}<small class="muted"
            >Only editable on the server's own machine.</small
          >{/if}
        <input
          value={mpvArgs}
          disabled={loopback !== true}
          oninput={(e) => (mpvArgs = e.currentTarget.value)}
          onchange={() => save({ mpv_extra_args: mpvArgs.split(/\s+/).filter(Boolean) })}
          placeholder="--fullscreen"
          spellcheck="false"
        />
      </label>
    </div>
  </details>
</section>

<style>
  h3 {
    font-size: 13px;
    font-weight: 600;
    color: var(--muted);
    margin-top: 12px;
  }
  .setting-row {
    display: grid;
    grid-template-columns: minmax(0, 1fr) minmax(190px, 230px);
    align-items: center;
    gap: 24px;
  }
  .setting-copy {
    display: grid;
    gap: 5px;
  }
  .setting-row select {
    width: 100%;
  }
  .advanced {
    margin-top: 12px;
    border-block: 1px solid var(--line);
  }
  .advanced summary {
    display: flex;
    align-items: center;
    justify-content: space-between;
    min-height: 56px;
    cursor: pointer;
    list-style: none;
    font-size: 14px;
    font-weight: 600;
  }
  .advanced summary::-webkit-details-marker {
    display: none;
  }
  .advanced summary:hover {
    color: var(--accent);
  }
  .advanced[open] summary :global(svg) {
    transform: rotate(180deg);
  }
  .advanced-fields {
    display: grid;
    gap: 24px;
    padding: 8px 0 24px;
  }
  b {
    font-weight: 550;
    font-size: 14px;
  }
  small {
    color: var(--muted);
    font-size: 13px;
  }
  .toggle {
    display: flex;
    min-height: 44px;
    align-items: center;
    justify-content: space-between;
    gap: 16px;
    cursor: pointer;
  }
  .toggle span {
    display: flex;
    gap: 8px;
    align-items: center;
  }
  .stack {
    display: flex;
    flex-direction: column;
    gap: 5px;
  }
  input[type="checkbox"] {
    appearance: none;
    width: 46px;
    height: 28px;
    border-radius: 999px;
    background: var(--surface-3);
    position: relative;
    flex-shrink: 0;
    cursor: pointer;
    padding: 0;
    border: 1px solid var(--muted);
    transition: background 0.15s;
  }
  input[type="checkbox"]::after {
    content: "";
    position: absolute;
    top: 2px;
    left: 2px;
    width: 22px;
    height: 22px;
    border-radius: 50%;
    background: #fff;
    transition: transform 0.15s;
  }
  input[type="checkbox"]:checked {
    background: var(--accent);
    border-color: var(--accent);
  }
  input[type="checkbox"]:disabled {
    opacity: 0.5;
    cursor: wait;
  }
  input[type="checkbox"]:checked::after {
    transform: translateX(18px);
  }
  code {
    font-size: 12.5px;
    word-break: break-all;
    color: var(--muted);
  }
  @media (max-width: 1199px) {
    .setting-row {
      grid-template-columns: minmax(0, 1fr);
      gap: 12px;
    }
  }
</style>
