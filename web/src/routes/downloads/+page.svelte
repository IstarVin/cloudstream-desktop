<script lang="ts">
  import { api, titleHref } from "#lib/api";
  import {
    ACTIVE,
    downloadFraction,
    downloadLabel,
    downloads,
    downloadStatusText,
  } from "#lib/downloads.svelte";
  import type { Download } from "#lib/types";
  import {
    ArrowUp,
    CircleAlert,
    Download as DownloadIcon,
    Pause,
    Play,
    RotateCw,
    Trash2,
    X,
  } from "@lucide/svelte";
  import { onMount } from "svelte";

  onMount(() => downloads.use());

  /** Still to finish, in queue order: running and waiting first, then paused, failed and stopped. */
  const queue = $derived(
    downloads.list
      .filter((d) => d.status !== "done")
      .sort((a, b) => rank(a) - rank(b) || a.position - b.position),
  );
  const pendingIds = $derived(queue.filter((d) => d.status === "pending").map((d) => d.id));
  /** Finished, by title, newest title first. */
  const finished = $derived.by(() => {
    const groups = new Map<string, Download[]>();
    for (const d of downloads.list.filter((d) => d.status === "done")) {
      const key = `${d.provider}\n${d.url}`;
      groups.set(key, [...(groups.get(key) ?? []), d]);
    }
    return [...groups.values()]
      .map((items) =>
        items.sort(
          (a, b) => (a.season ?? 0) - (b.season ?? 0) || (a.episode ?? 0) - (b.episode ?? 0),
        ),
      )
      .sort((a, b) => Math.max(...b.map((d) => d.updated)) - Math.max(...a.map((d) => d.updated)));
  });

  /** The status, and the link it is using. */
  function statusLine(d: Download) {
    const link =
      d.source && d.status !== "failed" ? `${d.source}${d.quality ? ` ${d.quality}` : ""}` : "";
    return [downloadStatusText(d), link].filter(Boolean).join(" · ");
  }

  function rank(d: Download) {
    return ACTIVE.has(d.status) ? (d.status === "pending" ? 1 : 0) : 2;
  }

  /** Moves a waiting download to the front of the queue. */
  function first(d: Download) {
    void downloads.reorder([d.id, ...pendingIds.filter((id) => id !== d.id)]);
  }

  /** What the dialog is asking about: delete a finished one, stop and delete a running one, or remove a failed one. */
  type Pending = { d: Download; kind: "delete" | "cancel" | "remove" };
  let pending = $state<Pending | null>(null);
  let working = $state(false);
  let dialog: HTMLDialogElement;
  function ask(d: Download, kind: Pending["kind"]) {
    pending = { d, kind };
    dialog.showModal();
  }
  /** A failed or stopped row with nothing on disk can go without asking. */
  function removeRow(d: Download) {
    if (d.bytesDone > 0) ask(d, "remove");
    else void downloads.remove(d, true);
  }
  /** Stays open and can be retried when the server refuses; ignores clicks while one is in flight. */
  async function confirm(files: boolean) {
    if (!pending || working) return;
    const { d, kind } = pending;
    working = true;
    try {
      const ok =
        kind === "cancel" ? await downloads.action(d, "cancel") : await downloads.remove(d, files);
      if (ok) dialog.close();
    } finally {
      working = false;
    }
  }
</script>

<div class="page">
  <div class="page-heading">
    <h1 class="page-title">Downloads</h1>
    <p>Episodes and movies saved on the server. They keep downloading when you close this page.</p>
  </div>

  {#if !downloads.connected}
    <div class="notice" role="status">
      <CircleAlert size={18} strokeWidth={1.8} aria-hidden="true" />
      <span>Lost the connection to the server. Reconnecting…</span>
    </div>
  {/if}

  {#if downloads.tools && !downloads.available}
    <div class="notice" role="status">
      <CircleAlert size={18} strokeWidth={1.8} aria-hidden="true" />
      <span>{downloads.unavailableReason}</span>
    </div>
  {/if}

  {#if queue.length}
    <h2 class="section-title">In progress <span class="muted">{queue.length}</span></h2>
    <ul class="rows">
      {#each queue as d (d.id)}
        {@const fraction = downloadFraction(d)}
        <li class={["row", d.status]}>
          {#if d.poster}<img
              class="art"
              src={d.poster}
              alt=""
              loading="lazy"
              referrerpolicy="no-referrer"
            />
          {:else}<span class="art" aria-hidden="true"></span>{/if}
          <div class="text">
            <a class="title" href={titleHref(d.provider, d.url)}>{d.title}</a>
            <span class="label">{downloadLabel(d)}</span>
            <span class="status">{statusLine(d)}</span>
            {#if d.status === "downloading" || d.status === "paused" || d.status === "resolving"}
              <span
                class={["bar", { indeterminate: fraction == null && d.status !== "paused" }]}
                role="progressbar"
                aria-label="Progress of {downloadLabel(d)}"
                aria-valuemin={0}
                aria-valuemax={100}
                aria-valuenow={fraction != null ? Math.round(fraction * 100) : undefined}
                aria-valuetext={fraction != null ? undefined : downloadStatusText(d)}
                ><span style:width={fraction != null ? `${fraction * 100}%` : undefined}
                ></span></span
              >
            {/if}
          </div>
          <div class="actions">
            {#if d.status === "pending" && pendingIds[0] !== d.id}
              <button
                class="icon"
                onclick={() => first(d)}
                aria-label="Download {downloadLabel(d)} next"
                title="Download next"
                ><ArrowUp size={18} strokeWidth={1.8} aria-hidden="true" /></button
              >
            {/if}
            {#if ACTIVE.has(d.status)}
              <button
                class="icon"
                onclick={() => downloads.action(d, "pause")}
                aria-label="Pause {downloadLabel(d)}"
                title="Pause"><Pause size={18} strokeWidth={1.8} aria-hidden="true" /></button
              >
            {:else if d.status === "paused"}
              <button
                class="icon"
                onclick={() => downloads.action(d, "resume")}
                aria-label="Resume {downloadLabel(d)}"
                title="Resume"><Play size={18} strokeWidth={1.8} aria-hidden="true" /></button
              >
            {:else}
              <button
                class="icon"
                onclick={() => downloads.action(d, "retry")}
                aria-label="Retry {downloadLabel(d)}"
                title="Retry"><RotateCw size={18} strokeWidth={1.8} aria-hidden="true" /></button
              >
            {/if}
            {#if d.status === "stopped" || d.status === "failed"}
              <button
                class="icon"
                onclick={() => removeRow(d)}
                aria-label="Remove {downloadLabel(d)}"
                title="Remove"><X size={18} strokeWidth={1.8} aria-hidden="true" /></button
              >
            {:else}
              <button
                class="icon"
                onclick={() => ask(d, "cancel")}
                aria-label="Stop {downloadLabel(d)} and delete what it has"
                title="Stop and delete"><X size={18} strokeWidth={1.8} aria-hidden="true" /></button
              >
            {/if}
          </div>
        </li>
      {/each}
    </ul>
  {/if}

  {#if finished.length}
    <h2 class="section-title">Downloaded</h2>
    {#each finished as items (items[0].provider + items[0].url)}
      {@const head = items[0]}
      <section class="group" aria-label={head.title}>
        <a class="group-head" href={titleHref(head.provider, head.url)}>
          {#if head.poster}<img
              class="art"
              src={head.poster}
              alt=""
              loading="lazy"
              referrerpolicy="no-referrer"
            />
          {:else}<span class="art" aria-hidden="true"></span>{/if}
          <span class="group-title">{head.title}</span>
          <span class="muted">{head.provider}</span>
        </a>
        <ul class="rows">
          {#each items as d (d.id)}
            <li class="row done">
              <div class="text">
                <span class="label strong">{downloadLabel(d)}</span>
                <span class="status"
                  >{downloadStatusText(d)}{d.fileName ? ` · ${d.fileName}` : ""}</span
                >
              </div>
              <div class="actions">
                <a
                  class="icon"
                  href={api.downloadFileUrl(d.id, true)}
                  download
                  data-sveltekit-reload
                  aria-label="Save {downloadLabel(d)} to this device"
                  title="Save to this device"
                  ><DownloadIcon size={18} strokeWidth={1.8} aria-hidden="true" /></a
                >
                <button
                  class="icon"
                  onclick={() => ask(d, "delete")}
                  aria-label="Delete {downloadLabel(d)}"
                  title="Delete"><Trash2 size={18} strokeWidth={1.8} aria-hidden="true" /></button
                >
              </div>
            </li>
          {/each}
        </ul>
      </section>
    {/each}
  {/if}

  {#if !downloads.loaded && !queue.length && !finished.length}
    <p class="muted loading" role="status">Loading downloads…</p>
  {:else if !queue.length && !finished.length}
    <div class="empty downloads-empty">
      <DownloadIcon size={32} strokeWidth={1.8} aria-hidden="true" />
      <h2>Nothing downloaded yet</h2>
      <p>
        Use the download button on an episode, a movie or a source to save it on the server. Links
        are picked with your download profile in Settings.
      </p>
      <a class="btn" href="/">Browse titles</a>
    </div>
  {/if}
</div>

<dialog
  bind:this={dialog}
  class="delete-dialog"
  aria-labelledby="delete-title"
  onclose={() => (pending = null)}
>
  {#if pending?.kind === "cancel"}
    <h2 id="delete-title">Stop {downloadLabel(pending.d)}?</h2>
    <p>The download stops and what it has saved so far is deleted from the server.</p>
    <div class="dialog-actions">
      <button class="btn" disabled={working} onclick={() => dialog.close()}>Keep downloading</button
      >
      <button class="btn danger" disabled={working} onclick={() => confirm(true)}
        >Stop and delete</button
      >
    </div>
  {:else if pending?.kind === "remove"}
    <h2 id="delete-title">Remove {downloadLabel(pending.d)}?</h2>
    <p>It is removed from this list and the part that was saved is deleted from the server.</p>
    <div class="dialog-actions">
      <button class="btn" disabled={working} onclick={() => dialog.close()}>Cancel</button>
      <button class="btn danger" disabled={working} onclick={() => confirm(true)}>Remove</button>
    </div>
  {:else}
    <h2 id="delete-title">Delete {pending ? downloadLabel(pending.d) : "download"}?</h2>
    <p>
      Delete the video and its subtitles from the server, or only remove it from this list and keep
      the files.
    </p>
    <div class="dialog-actions">
      <button class="btn" disabled={working} onclick={() => dialog.close()}>Cancel</button>
      <button class="btn" disabled={working} onclick={() => confirm(false)}>Keep files</button>
      <button class="btn danger" disabled={working} onclick={() => confirm(true)}
        >Delete files</button
      >
    </div>
  {/if}
</dialog>

<style>
  .notice {
    display: flex;
    align-items: center;
    gap: 10px;
    padding: 12px 14px;
    border-radius: var(--radius-sm);
    background: var(--surface-2);
    color: var(--muted);
    font-size: 14px;
  }
  .rows {
    list-style: none;
    margin: 0;
    padding: 0;
    display: grid;
    gap: 4px;
  }
  .row {
    display: flex;
    align-items: center;
    gap: 14px;
    padding: 10px 12px;
    border-radius: var(--radius-sm);
    background: var(--surface);
  }
  .row.failed .status {
    color: var(--danger);
  }
  .art {
    flex-shrink: 0;
    width: 44px;
    aspect-ratio: 2 / 3;
    object-fit: cover;
    border-radius: 6px;
    background: var(--surface-2);
  }
  .text {
    flex: 1;
    min-width: 0;
    display: grid;
    gap: 3px;
  }
  .title {
    font-weight: 650;
    overflow: hidden;
    text-overflow: ellipsis;
    white-space: nowrap;
  }
  .title:hover {
    text-decoration: underline;
  }
  .label {
    font-size: 14px;
    overflow: hidden;
    text-overflow: ellipsis;
    white-space: nowrap;
  }
  .label.strong {
    font-weight: 600;
  }
  .status {
    font-size: 12.5px;
    color: var(--muted);
    overflow-wrap: anywhere;
    font-variant-numeric: tabular-nums;
  }
  .bar {
    position: relative;
    height: 4px;
    margin-top: 4px;
    border-radius: 2px;
    background: var(--surface-3);
    overflow: hidden;
  }
  .bar > span {
    position: absolute;
    inset: 0 auto 0 0;
    background: var(--accent);
    border-radius: 2px;
    transition: width 600ms ease;
  }
  .row.paused .bar > span {
    background: var(--muted);
  }
  .bar.indeterminate > span {
    width: 30%;
    animation: slide 1.4s ease-in-out infinite;
  }
  @keyframes slide {
    from {
      left: -30%;
    }
    to {
      left: 100%;
    }
  }
  @media (prefers-reduced-motion: reduce) {
    .bar.indeterminate > span {
      animation: none;
      width: 100%;
      opacity: 0.4;
    }
  }
  .actions {
    display: flex;
    gap: 2px;
    flex-shrink: 0;
  }
  .icon {
    display: grid;
    place-items: center;
    width: 44px;
    height: 44px;
    border-radius: var(--radius-sm);
    color: var(--muted);
  }
  .icon:hover {
    background: var(--surface-2);
    color: var(--text);
  }
  .group {
    margin-bottom: 24px;
  }
  .group-head {
    display: flex;
    align-items: center;
    gap: 12px;
    margin-bottom: 8px;
  }
  .group-head .art {
    width: 36px;
  }
  .group-title {
    font-weight: 700;
    font-size: 16px;
  }
  .group-head:hover .group-title {
    text-decoration: underline;
  }
  .loading {
    margin-top: 24px;
  }
  .downloads-empty {
    max-width: 460px;
    margin: 24px auto 0;
  }
  .downloads-empty h2 {
    margin-top: 16px;
    color: var(--text);
    font-size: 22px;
  }
  .downloads-empty p {
    margin: 10px 0 20px;
    font-size: 14px;
  }
  .delete-dialog {
    max-width: 440px;
    padding: 24px;
    border: 1px solid var(--line);
    border-radius: var(--radius);
    background: var(--surface);
    color: var(--text);
  }
  .delete-dialog::backdrop {
    background: var(--overlay);
  }
  .delete-dialog p {
    margin: 10px 0 20px;
    color: var(--muted);
    font-size: 14px;
  }
  .dialog-actions {
    display: flex;
    flex-wrap: wrap;
    justify-content: flex-end;
    gap: 8px;
  }
  .btn.danger {
    color: var(--danger);
  }
  @media (max-width: 640px) {
    .row {
      gap: 10px;
      padding: 10px 8px;
    }
    .art {
      width: 36px;
    }
  }
</style>
