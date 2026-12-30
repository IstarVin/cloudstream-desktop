<script lang="ts">
  import {
    CircleAlert,
    CheckLine,
    Download,
    Layers,
    LoaderCircle,
    Pause,
    Trash2,
  } from "@lucide/svelte";
  import { tick } from "svelte";
  import { goto } from "$app/navigation";
  import {
    canChooseSource,
    downloadFraction,
    downloads,
    downloadStatusText,
  } from "../downloads.svelte";
  import { sources } from "../sources.svelte";
  import ActionMenu from "./ActionMenu.svelte";
  import ConfirmDialog from "./ConfirmDialog.svelte";

  /**
   * Downloads one episode or movie on the server, and shows how that is going: a progress ring while it downloads,
   * a check over a line once it's done. Clicking pauses, resumes or retries; a queued or resolving one opens the Downloads page,
   * and a finished one offers to delete it.
   * Holding it, a right click or the menu key opens the sources to pick the one to download, as in Cloudstream.
   */
  let {
    provider,
    url,
    data,
    label,
    title: of,
    size = 19,
    menu = false,
  }: {
    provider: string;
    url: string;
    data: string;
    label: string;
    /** The title an episode is of; without one [label] is the title. */
    title?: string;
    size?: number;
    /** A click offers the choice of a source too, where there is room to say so. */
    menu?: boolean;
  } = $props();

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
  /** Finished, with its file still there: what is left to do with it is deleting it. */
  const done = $derived(d?.status === "done" && !d.missing);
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
            : done
              ? "click to delete"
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
  const choosable = $derived(downloads.available && canChooseSource(d));
  /** What a click does, as the menu words it. */
  const action = $derived(
    gone
      ? "Download again"
      : idle
        ? "Download"
        : d!.status === "paused"
          ? "Resume download"
          : d!.status === "failed"
            ? "Retry download"
            : "Open Downloads",
  );
  /** The tooltip carries the live progress. */
  const title = $derived(
    (idle || unavailable ? ariaLabel : `${label}: ${downloadStatusText(d!)} (${hint})`) +
      (choosable && !menu ? "\nRight-click or hold to choose the source" : ""),
  );

  /** True while a request is in flight, so a double tap doesn't send it twice. */
  let busy = $state(false);
  const working = $derived(busy || downloads.isStarting(provider, data));

  function choose() {
    if (!choosable || working) return;
    sources.chooseDownload({
      provider,
      url,
      data,
      title: of ?? label,
      label: of ? label : null,
    });
  }

  let button = $state<HTMLButtonElement>();
  /** The delete is being asked about; dropped if the download stops being a finished one meanwhile. */
  let asking = $state(false);
  $effect(() => {
    if (!done) asking = false;
  });
  async function remove() {
    const target = d;
    asking = false;
    if (!target || !(await downloads.remove(target, true))) return;
    // The button that had the menu is gone, and the one in its place takes the focus.
    await tick();
    button?.focus({ preventScroll: true });
  }

  // iOS sends no `contextmenu` for a held button, so touches are timed here.
  const HOLD_MS = 500;
  let timer: ReturnType<typeof setTimeout> | undefined;
  /** The press on the button has opened the sources already, so what follows from it does nothing. */
  let held = false;
  function press(e: PointerEvent) {
    held = false;
    release();
    if (e.pointerType === "mouse" || !choosable) return;
    timer = setTimeout(hold, HOLD_MS);
  }
  function release() {
    clearTimeout(timer);
  }
  function hold() {
    release();
    if (held) return;
    held = true;
    choose();
  }
  function contextmenu(e: MouseEvent) {
    if (!choosable) return;
    e.preventDefault();
    hold();
  }
  $effect(() => release);

  /** The click that ends a hold must not open the menu over the sources it opened. */
  function openMenu(e: MouseEvent) {
    if (held && e.detail) e.preventDefault();
    held = false;
  }

  async function click(e?: MouseEvent) {
    // A key press comes without a pointer before it.
    const opened = held && !!e?.detail;
    held = false;
    if (working || opened) return;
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

{#snippet icon()}
  {#if !d || idle}
    <Download {size} strokeWidth={1.8} aria-hidden="true" />
  {:else if d.status === "done"}
    <CheckLine {size} strokeWidth={1.8} aria-hidden="true" />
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
{/snippet}

{#if done || (menu && choosable)}
  <ActionMenu
    label={ariaLabel}
    items={[
      done
        ? { label: "Delete download", icon: Trash2, danger: true, onclick: () => (asking = true) }
        : { label: action, icon: Download, onclick: () => void click() },
      ...(menu && choosable ? [{ label: "Choose source", icon: Layers, onclick: choose }] : []),
    ]}
  >
    {#snippet trigger(target)}
      <button
        bind:this={button}
        class={["download", !gone && d?.status]}
        popovertarget={target}
        onclick={openMenu}
        onpointerdown={menu ? undefined : press}
        onpointerup={release}
        onpointercancel={release}
        onpointerleave={release}
        oncontextmenu={menu ? undefined : contextmenu}
        aria-label={ariaLabel}
        aria-busy={working}
        {title}>{@render icon()}</button
      >
    {/snippet}
  </ActionMenu>
{:else}
  <button
    bind:this={button}
    class={["download", !gone && d?.status]}
    onclick={click}
    onpointerdown={press}
    onpointerup={release}
    onpointercancel={release}
    onpointerleave={release}
    oncontextmenu={contextmenu}
    disabled={unavailable}
    aria-label={ariaLabel}
    aria-busy={working}
    {title}>{@render icon()}</button
  >
{/if}

{#if asking}
  <ConfirmDialog
    title="Delete {of ? `${of} · ${label}` : label}?"
    confirm="Delete"
    onconfirm={remove}
    oncancel={() => (asking = false)}
  >
    <p>The video and its subtitles are deleted from the server.</p>
  </ConfirmDialog>
{/if}

<style>
  .download {
    flex-shrink: 0;
    display: grid;
    place-items: center;
    width: 44px;
    height: 44px;
    border-radius: var(--radius-control);
    color: var(--muted);
    /* Holding it is ours. */
    -webkit-touch-callout: none;
    user-select: none;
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
