<script lang="ts">
  import { CircleAlert, CircleCheck, Download, LoaderCircle, Pause } from "@lucide/svelte";
  import { goto } from "$app/navigation";
  import { downloadFraction, downloads, downloadStatusText } from "../downloads.svelte";

  /**
   * Downloads one episode or movie on the server, and shows how that is going: a progress ring while it downloads,
   * a check once it's done. Clicking pauses, resumes or retries; a queued, resolving or finished one opens the Downloads page.
   */
  let {
    provider,
    url,
    data,
    label,
    size = 19,
  }: { provider: string; url: string; data: string; label: string; size?: number } = $props();

  const d = $derived(downloads.find(provider, data));
  const fraction = $derived(d ? downloadFraction(d) : null);
  const R = 9;
  const C = 2 * Math.PI * R;

  /** The status in a word, for a label that doesn't change as bytes and speed do. */
  const WORD: Record<string, string> = {
    pending: "Queued",
    resolving: "Loading links",
    downloading: "Downloading",
    paused: "Paused",
    done: "Downloaded",
    failed: "Failed",
  };
  /** Finished, but the file has since left the server: downloading it again is what's on offer. */
  const gone = $derived(d?.status === "done" && !!d.missing);
  const idle = $derived(!d || d.status === "stopped" || gone);
  const unavailable = $derived(!downloads.available && idle);
  /** What a click does. */
  const hint = $derived(
    !d
      ? ""
      : d.status === "downloading"
        ? "click to pause"
        : d.status === "paused"
          ? "click to resume"
          : d.status === "failed"
            ? "click to retry"
            : "opens Downloads",
  );
  /** Stable while it downloads: no bytes, speed or time left, which would be re-announced on every update. */
  const name = $derived(
    unavailable
      ? downloads.unavailableReason
      : gone
        ? "File no longer on the server (click to download again)"
        : idle
          ? "Download"
          : `${d!.status === "pending" && d!.error ? "Waiting" : WORD[d!.status]} (${hint})`,
  );
  const ariaLabel = $derived(`${label}: ${name}`);
  /** The tooltip carries the live progress. */
  const title = $derived(
    idle || unavailable ? ariaLabel : `${label}: ${downloadStatusText(d!)} (${hint})`,
  );

  /** True while a request is in flight, so a double tap doesn't send it twice. */
  let busy = $state(false);
  const working = $derived(busy || downloads.isStarting(provider, data));

  async function click() {
    if (working) return;
    busy = true;
    try {
      if (!d || idle) await downloads.start({ provider, url, data });
      else if (d.status === "downloading") await downloads.action(d, "pause");
      else if (d.status === "paused") await downloads.action(d, "resume");
      else if (d.status === "failed") await downloads.action(d, "retry");
      else await goto("/downloads");
    } finally {
      busy = false;
    }
  }
</script>

<button
  class={["download", !gone && d?.status]}
  onclick={click}
  disabled={unavailable}
  aria-label={ariaLabel}
  aria-busy={working}
  {title}
>
  {#if !d || idle}
    <Download {size} strokeWidth={1.8} aria-hidden="true" />
  {:else if d.status === "done"}
    <CircleCheck {size} strokeWidth={1.8} aria-hidden="true" />
  {:else if d.status === "failed"}
    <CircleAlert {size} strokeWidth={1.8} aria-hidden="true" />
  {:else if d.status === "downloading" && fraction != null}
    <svg width={size + 3} height={size + 3} viewBox="0 0 22 22" aria-hidden="true">
      <circle class="track" cx="11" cy="11" r={R} />
      <circle
        class="fill"
        cx="11"
        cy="11"
        r={R}
        stroke-dasharray={C}
        stroke-dashoffset={C * (1 - fraction)}
      />
    </svg>
  {:else if d.status === "paused"}
    <Pause {size} strokeWidth={1.8} aria-hidden="true" />
  {:else}
    <span class="spin"><LoaderCircle {size} strokeWidth={1.8} aria-hidden="true" /></span>
  {/if}
</button>

<style>
  .download {
    flex-shrink: 0;
    display: grid;
    place-items: center;
    width: 44px;
    height: 44px;
    border-radius: var(--radius-control);
    color: var(--muted);
    transition:
      background-color 150ms ease,
      color 150ms ease;
  }
  .download:hover:not(:disabled) {
    background: var(--accent-soft);
    color: var(--text);
  }
  .download:disabled {
    opacity: 0.4;
    cursor: default;
  }
  .download.done,
  .download.downloading {
    color: var(--accent);
  }
  .download.failed {
    color: var(--danger);
  }
  svg {
    transform: rotate(-90deg);
  }
  circle {
    fill: none;
    stroke-width: 2.2;
  }
  .track {
    stroke: var(--surface-3);
  }
  .fill {
    stroke: currentColor;
    stroke-linecap: round;
    transition: stroke-dashoffset 600ms ease;
  }
  .spin {
    display: grid;
    animation: spin 1s linear infinite;
  }
  @keyframes spin {
    to {
      transform: rotate(360deg);
    }
  }
  @media (prefers-reduced-motion: reduce) {
    .spin {
      animation: none;
    }
  }
</style>
