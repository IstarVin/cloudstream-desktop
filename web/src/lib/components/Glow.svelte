<script lang="ts">
  import { prefersReducedMotion } from "svelte/motion";
  import { fade } from "svelte/transition";

  /**
   * The page's colour, taken from a title's picture: blurred, dark, behind everything and still while the page scrolls.
   * It goes on where the hero's picture ends.
   */
  let {
    picture,
    recedes = false,
  }: {
    /** One that has loaded already, so that it fades in rather than jumps. Another one crossfades with it. */
    picture: string | undefined;
    /** Goes out as the page scrolls on, where what follows the hero isn't about its title. */
    recedes?: boolean;
  } = $props();

  const duration = $derived(prefersReducedMotion.current ? 0 : 600);
</script>

<div class={["glow", { recedes }]} aria-hidden="true">
  <div class={["light", { lit: picture }]}>
    {#each picture ? [picture] : [] as src (src)}
      <img {src} alt="" referrerpolicy="no-referrer" transition:fade={{ duration }} />
    {/each}
  </div>
</div>

<style>
  .glow {
    position: fixed;
    inset: 0;
    z-index: -1;
    overflow: hidden;
    pointer-events: none;
    mask-image: linear-gradient(#000 40%, rgb(0 0 0 / 0.55));
  }
  /*
   * The picture gives only its hue: the lightness is this grey's, so that text is as readable over a white picture as over
   * a dark one.
   */
  .light {
    position: absolute;
    inset: 0;
    isolation: isolate;
    background: #1f1f1f;
    opacity: 0;
    transition: opacity 600ms;
  }
  .light.lit {
    opacity: 1;
  }
  img {
    position: absolute;
    inset: 0;
    width: 100%;
    height: 100%;
    object-fit: cover;
    filter: blur(80px);
    mix-blend-mode: color;
    /* Half the picture's colour; all of it looks painted. */
    opacity: 0.5;
    /* A blur fades at the edges; this keeps them outside the window. */
    transform: scale(1.3);
  }
  /* Without scroll timelines it stays, as on the title page. */
  @supports (animation-timeline: scroll()) {
    .recedes {
      animation-name: recede;
      /* The scroll sets the pace, but Firefox wants a duration. */
      animation-duration: 1ms;
      animation-timing-function: linear;
      animation-fill-mode: both;
      animation-timeline: scroll(root);
      animation-range: 40vh 180vh;
    }
  }
  @keyframes recede {
    to {
      opacity: 0;
    }
  }
  @media (prefers-reduced-motion: reduce) {
    .light {
      transition: none;
    }
  }
</style>
