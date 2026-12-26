<script lang="ts">
  import { onDestroy } from "svelte";
  import { handsBackFocus } from "../../player/prompt-focus";
  import { SKIP_PROMPT_MS, skipShown } from "../../player/rules";

  /** Offers to skip the range the position is in. One of these lives as long as its range. */
  let {
    name,
    controls,
    onskip,
  }: {
    /** What is skipped, such as "opening". */
    name: string;
    /** Whether the controls are on screen. */
    controls: boolean;
    onskip: () => void;
  } = $props();

  const since = Date.now();
  let ranOut = $state(false);
  const timer = setTimeout(() => (ranOut = true), SKIP_PROMPT_MS);
  onDestroy(() => clearTimeout(timer));

  let hovered = $state(false);
  let focused = $state(false);
</script>

{#if skipShown(ranOut, controls, hovered || focused)}
  <button
    class={["skip-prompt", { alone: !controls }]}
    onclick={onskip}
    onpointerenter={() => (hovered = true)}
    onpointerleave={() => (hovered = false)}
    onfocus={() => (focused = true)}
    onblur={() => (focused = false)}
    {@attach handsBackFocus}
  >
    Skip {name}
    {#if !controls}
      <!-- Picks up where the time is, however late the controls left. -->
      <span
        class="time-left"
        style:animation-duration="{SKIP_PROMPT_MS}ms"
        style:animation-delay="{since - Date.now()}ms"
        aria-hidden="true"
      ></span>
    {/if}
  </button>
{/if}

<style>
  .skip-prompt {
    position: relative;
    overflow: hidden;
    display: inline-flex;
    align-items: center;
    min-height: 48px;
    padding: 0 18px;
    border: 1px solid rgb(255 255 255 / 0.16);
    border-radius: var(--radius-lg);
    background: rgb(0 0 0 / 0.6);
    color: #fff;
    font-size: var(--fs-body-app);
    font-weight: 600;
  }
  /* Alone over the picture it has to be seen. */
  .skip-prompt.alone {
    border-color: transparent;
    background: var(--accent);
    color: var(--accent-ink);
  }
  .time-left {
    position: absolute;
    inset: auto 0 0;
    height: 3px;
    background: color-mix(in srgb, var(--accent-ink) 45%, transparent);
    transform-origin: left;
    animation: run-out linear forwards;
  }
  @keyframes run-out {
    to {
      transform: scaleX(0);
    }
  }
</style>
