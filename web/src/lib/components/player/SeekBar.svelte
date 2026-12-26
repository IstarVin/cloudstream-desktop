<script lang="ts">
  import { onDestroy } from "svelte";
  import { formatTime } from "../../api";
  import type { SkipRange } from "../../types";

  let {
    position,
    duration,
    buffered,
    skips,
    onseek,
    onscrub,
  }: {
    position: number;
    duration: number;
    buffered: number;
    skips: SkipRange[];
    onseek: (seconds: number) => void;
    /** The drag position while scrubbing, null on release. */
    onscrub?: (seconds: number | null) => void;
  } = $props();

  let drag = $state<number | null>(null);
  let hover = $state<{ x: number; t: number } | null>(null);
  const shown = $derived(drag ?? position);
  const pct = (t: number) => (duration > 0 ? Math.min(100, (t / duration) * 100) : 0);

  /** Ends a drag that `change` didn't; [commit] seeks to where it got to. */
  function release(commit: boolean) {
    if (drag == null) return;
    if (commit) onseek(drag);
    drag = null;
    onscrub?.(null);
  }
  // A disabled input gets no more pointer events.
  $effect(() => {
    if (duration <= 0) release(false);
  });
  onDestroy(() => release(false));

  function hoverAt(e: PointerEvent) {
    if (e.pointerType !== "mouse" || duration <= 0) return;
    const r = (e.currentTarget as HTMLElement).parentElement!.getBoundingClientRect();
    const f = Math.min(1, Math.max(0, (e.clientX - r.left) / r.width));
    hover = { x: f * 100, t: f * duration };
  }
</script>

<div class={["seek", { dragging: drag != null }]}>
  <div class="track">
    <div class="buffered" style:width="{pct(buffered)}%"></div>
    {#each skips as s (s.start)}
      <div
        class="skip"
        style:left="{pct(s.start)}%"
        style:width="{pct(s.end) - pct(s.start)}%"
      ></div>
    {/each}
    <!-- Over the marks, so that they only show ahead and don't hide where the position is. -->
    <div class="played" style:width="{pct(shown)}%"></div>
  </div>
  {#if hover}
    <div class="tip" style:left="clamp(32px, {hover.x}%, calc(100% - 32px))">
      {formatTime(hover.t)}
    </div>
  {/if}
  <input
    type="range"
    min="0"
    max={duration || 1}
    step="0.1"
    value={shown}
    aria-label="Seek"
    aria-valuetext={`${formatTime(shown)} of ${formatTime(duration)}`}
    disabled={duration <= 0}
    onpointermove={hoverAt}
    onpointerleave={() => (hover = null)}
    onpointerup={() => setTimeout(() => release(true))}
    onpointercancel={() => release(false)}
    oninput={(e) => {
      drag = Number(e.currentTarget.value);
      onscrub?.(drag);
    }}
    onchange={(e) => {
      onseek(Number(e.currentTarget.value));
      drag = null;
      onscrub?.(null);
    }}
  />
</div>

<style>
  /* A touch area much higher than the bar, which grows in the middle of it without moving. */
  .seek {
    position: relative;
    height: 48px;
    display: flex;
    align-items: center;
    touch-action: none;
  }
  .track {
    position: relative;
    width: 100%;
    height: 6px;
    border-radius: var(--radius-full);
    overflow: hidden;
    background: rgb(255 255 255 / 0.3);
    transition: height 180ms ease;
  }
  .seek.dragging .track,
  .seek:has(input:active:not(:disabled)) .track,
  .seek:has(input:focus-visible) .track {
    height: 10px;
    transition-duration: 140ms;
  }
  /* A tap leaves :hover behind, so only where there is a pointer to hover with. */
  @media (hover: hover) {
    .seek:has(input:hover:not(:disabled)) .track {
      height: 10px;
      transition-duration: 140ms;
    }
  }
  /* There is no thumb to show the focus on, so the whole bar does. */
  .seek:has(input:focus-visible) .track {
    outline: 2px solid #fff;
    outline-offset: 3px;
  }
  .buffered,
  .played,
  .skip {
    position: absolute;
    top: 0;
    bottom: 0;
    left: 0;
    border-radius: inherit;
  }
  .buffered {
    background: color-mix(in srgb, var(--accent) 35%, transparent);
  }
  .skip {
    position: absolute;
    top: 0;
    bottom: 0;
    left: 0;
    border-radius: inherit;
  }
  .buffered {
    background: color-mix(in srgb, var(--accent) 35%, transparent);
  }
  .played {
    background: var(--accent);
  }
  .skip {
    background: var(--good);
    opacity: 0.8;
    border-radius: 0;
  }
  .tip {
    position: absolute;
    bottom: 36px;
    transform: translateX(-50%);
    padding: 3px 7px;
    border-radius: var(--radius-sm);
    background: rgb(0 0 0 / 0.8);
    font-size: var(--fs-body-sm);
    font-variant-numeric: tabular-nums;
    white-space: nowrap;
    pointer-events: none;
  }
  input {
    position: absolute;
    inset: 0;
    width: 100%;
    height: 100%;
    margin: 0;
    padding: 0;
    /* The page's field border would inset the values from the bar's ends. */
    border: 0;
    opacity: 0;
    cursor: pointer;
    appearance: none;
    background: transparent;
  }
  /* The native thumb insets the value range by half its width; without one, the pointer maps to
     the bar's very ends. */
  input::-webkit-slider-thumb {
    appearance: none;
    width: 0;
    height: 0;
    border: 0;
  }
  input::-moz-range-thumb {
    width: 0;
    height: 0;
    border: 0;
  }
  input:disabled {
    cursor: default;
  }
</style>
