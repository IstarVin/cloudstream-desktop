<script lang="ts">
  import { Lock, Play } from "@lucide/svelte";
  import { fade } from "svelte/transition";

  /** The speed that is held or locked on, in a pill at the top of the player and of the remote's poster. */
  let {
    speed,
    locked,
    holding,
    under = false,
  }: {
    speed: number;
    locked: boolean;
    holding: boolean;
    /** Below the player's top row of controls. */
    under?: boolean;
  } = $props();
</script>

<div class={["held-speed", "lit-edge", { under }]} role="status" out:fade={{ duration: 180 }}>
  <span class="words">{speed}×</span>
  {#if locked}
    <Lock size={16} strokeWidth={1.8} aria-label="locked" />
    <!-- Says that the press was taken, and what it can do now. -->
    {#if holding}<span class="words hint">Swipe down to unlock</span>{/if}
  {:else}
    <span class="arrows" aria-hidden="true">
      {#each [0, 1, 2] as turn (turn)}
        <span style:animation-delay="{turn * 250 - 750}ms">
          <Play size={14} strokeWidth={1.8} fill="currentColor" />
        </span>
      {/each}
    </span>
  {/if}
</div>

<style>
  .held-speed {
    position: absolute;
    top: calc(16px + env(safe-area-inset-top, 0px));
    left: 50%;
    translate: -50%;
    display: flex;
    align-items: center;
    gap: 8px;
    min-height: 40px;
    padding: 0 16px;
    border-radius: var(--radius-full);
    background: color-mix(in srgb, var(--surface-3) 72%, transparent);
    font-size: var(--fs-body-lg);
    font-weight: 600;
    font-variant-numeric: tabular-nums;
    white-space: nowrap;
    pointer-events: none;
    z-index: 2;
    animation: pill-in 180ms cubic-bezier(0, 0, 0.2, 1);
  }
  .held-speed.under {
    top: calc(60px + max(10px, env(safe-area-inset-top, 0px)));
  }
  @keyframes pill-in {
    from {
      opacity: 0;
      scale: 0.9;
    }
  }
  /*
   * Centred by the letters and not by their line, which sits high at some zoom levels. Where the trim isn't known, the
   * low line height does most of it.
   */
  .held-speed .words {
    line-height: 1;
    text-box: trim-both cap alphabetic;
  }
  .held-speed .hint {
    color: rgb(255 255 255 / 0.75);
    font-size: var(--fs-body);
    font-weight: 500;
    animation: pill-in 180ms ease-out;
  }
  /* The icon has room beside its triangle, which would part the three. */
  .arrows {
    display: flex;
  }
  /* Each is lit at once when its turn comes, and dims as the next one's does. */
  .arrows span {
    display: flex;
    animation: arrow 750ms linear infinite;
  }
  /* Between them only: after the last it would take from the pill's own room at that end. */
  .arrows span + span {
    margin-left: -2.8px;
  }
  @keyframes arrow {
    33.33%,
    100% {
      opacity: 0.35;
    }
  }
  @media (prefers-reduced-motion: reduce) {
    .held-speed,
    .held-speed .hint,
    .arrows span {
      animation: none;
    }
  }
</style>
