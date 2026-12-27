<script lang="ts">
  import { ChevronLeft, ChevronRight, Minus, Pause, Play, Plus } from "@lucide/svelte";
  import { onMount, tick } from "svelte";
  import { formatTime } from "../../api";
  import {
    describeDelay,
    lineAt,
    lineProgress,
    type SubtitleLine,
  } from "../../player/subtitle-lines";
  import { webPlayer } from "../../web-player.svelte";

  // The subtitle's lines beside the running video: pressing the one that is being said has it start now. The buttons
  // under them move all lines by a little. Everything takes effect at once.

  const p = webPlayer;
  /** How long the list stays where it was scrolled to before it follows the video again. */
  const FOLLOW_AGAIN_MS = 4000;

  let lines = $state.raw<SubtitleLine[]>([]);
  let clock = $state(0);
  const delay = $derived(p.subtitleDelay);
  const current = $derived(lineAt(lines, clock - delay));
  let list = $state<HTMLElement | null>(null);
  let touchedAt = 0;

  onMount(() => {
    const read = () => {
      const now = p.subtitleLines();
      const last = now.at(-1);
      // The same ones aren't drawn again.
      if (now.length !== lines.length || last?.end !== lines.at(-1)?.end) lines = now;
    };
    const follow = () => (clock = (p.video?.currentTime ?? 0) * 1000);
    follow();
    read();
    const following = setInterval(follow, 200);
    // A file may still be loading, and a stream's own lines come in as it plays.
    const reading = setInterval(read, 1000);
    return () => {
      clearInterval(following);
      clearInterval(reading);
    };
  });

  // Another subtitle can be turned on meanwhile, by the keyboard.
  $effect(() => {
    void p.subtitle;
    void p.embeddedSub;
    void p.textTrack;
    lines = p.subtitleLines();
  });

  let placed = false;
  $effect(() => {
    const at = Math.max(current, 0);
    if (!list || !lines.length) return;
    if (placed && Date.now() - touchedAt < FOLLOW_AGAIN_MS) return;
    void tick().then(() => {
      const row = list?.children[at];
      if (!list || !(row instanceof HTMLElement)) return;
      const top = row.offsetTop - list.scrollTop;
      const seen = top >= 0 && top + row.offsetHeight <= list.clientHeight * 0.75;
      if (placed && seen) return;
      list.scrollTo({
        top: row.offsetTop - list.clientHeight / 3,
        behavior:
          placed && !matchMedia("(prefers-reduced-motion: reduce)").matches ? "smooth" : "auto",
      });
      placed = true;
    });
  });

  const touched = () => (touchedAt = Date.now());
  function sync(line: SubtitleLine) {
    touchedAt = 0;
    p.syncSubtitle(line);
  }
</script>

<p class="hint">
  {#if !p.canSync}
    Turn on a subtitle to sync it.
  {:else if lines.length}
    Tap the line you hear.
  {:else if p.subtitle == null}
    Lines appear here as the video loads. The buttons below work without them.
  {:else}
    Reading the subtitle…
  {/if}
</p>
<div
  class="body"
  tabindex="-1"
  bind:this={list}
  onwheel={touched}
  ontouchmove={touched}
  onkeydown={touched}
  role="presentation"
>
  {#each lines as line, i (i)}
    {@const said = lineProgress(line, clock - delay)}
    {@const now = i === current && said != null}
    <button
      class={["line", { now, passed: i <= current && said == null }]}
      aria-current={now ? "true" : undefined}
      onclick={() => sync(line)}
    >
      <small>{formatTime(Math.max(0, line.start + delay) / 1000)}</small>
      <span>{line.text}</span>
      {#if said != null}
        <span class="said" aria-hidden="true"><span style:transform="scaleX({said})"></span></span>
      {/if}
    </button>
  {/each}
</div>
<footer>
  <button
    class="nudge"
    onclick={() => p.toggle()}
    aria-label={p.paused ? "Play video" : "Pause video"}
  >
    {#if p.paused}<Play size={20} aria-hidden="true" />{:else}<Pause
        size={20}
        aria-hidden="true"
      />{/if}
  </button>
  {#snippet nudge(by: number, label: string, Icon: typeof Plus)}
    <button
      class="nudge"
      disabled={!p.canSync}
      onclick={() => p.setSubtitleDelay(p.subtitleDelay + by)}
      aria-label={label}
      title={label}><Icon size={20} aria-hidden="true" /></button
    >
  {/snippet}
  {@render nudge(-1000, "1 second earlier", ChevronLeft)}
  {@render nudge(-100, "0.1 seconds earlier", Minus)}
  <span class="delay" role="status">{describeDelay(delay)}</span>
  {@render nudge(100, "0.1 seconds later", Plus)}
  {@render nudge(1000, "1 second later", ChevronRight)}
  <button class="reset" disabled={!delay} onclick={() => p.setSubtitleDelay(0)}>Reset</button>
</footer>

<style>
  .hint {
    margin: 0;
    padding: 0 20px 8px;
    color: var(--muted);
    font-size: var(--fs-body-sm);
  }
  .body {
    /* What the lines' places are measured from. */
    position: relative;
    flex: 1 1 auto;
    overflow-y: auto;
    padding: 0 8px 8px;
  }
  .body:focus {
    outline: none;
  }
  .line {
    position: relative;
    width: 100%;
    min-height: 48px;
    display: flex;
    align-items: center;
    gap: 12px;
    padding: 12px;
    border-radius: var(--radius);
    text-align: left;
    white-space: pre-line;
    transition: background-color 150ms ease;
  }
  .line:hover {
    background: var(--surface-2);
  }
  .line.passed {
    color: var(--muted);
  }
  .line.now {
    background: var(--selected);
    font-weight: 600;
  }
  .line small {
    flex: none;
    min-width: 44px;
    color: var(--muted);
    font-size: var(--fs-sm);
    font-weight: 400;
    font-variant-numeric: tabular-nums;
  }
  /* In the space under the words, so that no line moves when it comes and goes. */
  .said {
    position: absolute;
    inset: auto 12px 7px;
    height: 3px;
    border-radius: 2px;
    background: color-mix(in srgb, var(--accent) 20%, transparent);
    overflow: hidden;
  }
  .said span {
    display: block;
    height: 100%;
    background: var(--accent);
    transform-origin: left;
    /* As long as the time between two readings of the clock. */
    transition: transform 200ms linear;
  }
  @media (prefers-reduced-motion: reduce) {
    .said span {
      transition: none;
    }
  }
  footer {
    flex: none;
    display: flex;
    align-items: center;
    padding: 6px 8px;
    border-top: 1px solid var(--line);
  }
  .nudge {
    width: 44px;
    height: 44px;
    flex: 0 1 44px;
    min-width: 32px;
    display: grid;
    place-items: center;
    border-radius: 50%;
  }
  .nudge:hover:enabled,
  .reset:hover:enabled {
    background: var(--surface-2);
  }
  .delay {
    flex: 1;
    text-align: center;
    font-size: var(--fs-body-sm);
    font-variant-numeric: tabular-nums;
  }
  .reset {
    min-height: 44px;
    padding: 0 10px;
    border-radius: var(--radius);
    font-weight: 600;
  }
  footer button:disabled {
    opacity: 0.4;
  }
</style>
