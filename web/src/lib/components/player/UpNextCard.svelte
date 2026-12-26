<script lang="ts">
  import { handsBackFocus } from "../../player/prompt-focus";
  import type { Episode } from "../../types";

  /** The countdown to the next episode, at the end of one. The player gives it its frame and buttons. */
  let {
    seconds,
    episode,
    onplay,
    oncancel,
    arrived,
  }: {
    seconds: number;
    episode: Episode | undefined;
    onplay: () => void;
    oncancel: () => void;
    /** Numbers the card among the player's prompts. */
    arrived: (node: HTMLElement) => void;
  } = $props();

  /** A picture that didn't load is left out. */
  let broken = $state("");
  const picture = $derived(episode?.poster && episode.poster !== broken ? episode.poster : null);
</script>

<div class="card up-next" {@attach handsBackFocus} {@attach arrived}>
  <div class="next">
    {#if picture}
      <img src={picture} alt="" referrerpolicy="no-referrer" onerror={() => (broken = picture)} />
    {/if}
    <div class="words">
      <small>Up next in {seconds}</small>
      <b>{episode?.name ?? "Next episode"}</b>
    </div>
  </div>
  <div class="row">
    <button class="btn primary" onclick={onplay}>Play now</button>
    <button class="btn" onclick={oncancel}>Cancel</button>
  </div>
</div>

<style>
  .up-next {
    width: 292px;
    max-width: 100%;
  }
  .next {
    display: flex;
    align-items: center;
    gap: 12px;
  }
  img {
    width: 96px;
    height: 54px;
    flex-shrink: 0;
    object-fit: cover;
    border-radius: var(--radius-sm);
  }
  .words {
    display: flex;
    flex-direction: column;
    gap: 2px;
    min-width: 0;
  }
  small {
    font-size: var(--fs-sm);
    line-height: 16px;
    color: var(--muted);
  }
  b {
    display: -webkit-box;
    -webkit-line-clamp: 2;
    line-clamp: 2;
    -webkit-box-orient: vertical;
    overflow: hidden;
    overflow-wrap: anywhere;
    font-size: var(--fs-body);
    font-weight: 600;
    line-height: 18px;
  }
  /* A low window: the card has to fit between the top row and the control bar. */
  @container (max-height: 479px) or ((max-height: 599px) and (min-width: 568px)) {
    img {
      width: 64px;
      height: 36px;
    }
    b {
      -webkit-line-clamp: 1;
      line-clamp: 1;
    }
  }
</style>
