<script lang="ts">
  import { api, titleHref } from "#lib/api";
  import {
    ACTIVE,
    bulkTargets,
    downloadFraction,
    downloadLabel,
    downloads,
    downloadStatusText,
  } from "#lib/downloads.svelte";
  import { player } from "#lib/player.svelte";
  import { sources } from "#lib/sources.svelte";
  import type { Download } from "#lib/types";
  import {
    ArrowUp,
    CircleAlert,
    Download as DownloadIcon,
    ListChecks,
    Pause,
    Play,
    RotateCw,
    Trash2,
    X,
  } from "@lucide/svelte";
  import { onMount, tick } from "svelte";
  import { SvelteSet } from "svelte/reactivity";

  onMount(() => downloads.useWhileVisible());

  /** Actions can't reach the server while the stream is down; they would only fail or act on a stale list. */
  const offline = $derived(!downloads.connected);
  /** What has a request in flight (a row's id or "bulk"), so a double click doesn't send it twice. */
  const inflight = new SvelteSet<string>();
  async function guard(key: string, run: () => unknown) {
    if (inflight.has(key)) return;
    inflight.add(key);
    try {
      await run();
    } finally {
      inflight.delete(key);
    }
  }
  const rowKey = (d: Download) => `row:${d.id}`;

  /** Plays a saved download where Play plays everywhere else: this browser, mpv or the chosen cast device. */
  function play(d: Download) {
    void guard(rowKey(d), () =>
      sources.play({
        provider: d.provider,
        url: d.url,
        data: d.data,
        title: d.title,
        label: d.episode != null ? downloadLabel(d) : null,
      }),
    );
  }
  const bulk = (action: Parameters<typeof downloads.bulk>[0], targets: Download[]) =>
    guard("bulk", () => downloads.bulk(action, targets));

  /** The button that pauses, resumes or retries a row, depending on its state. */
  function primary(d: Download) {
    if (ACTIVE.has(d.status)) return { action: "pause", label: "Pause", Icon: Pause } as const;
    if (d.status === "paused") return { action: "resume", label: "Resume", Icon: Play } as const;
    return { action: "retry", label: "Retry", Icon: RotateCw } as const;
  }

  /** Still to finish, in queue order: running and waiting first, then paused, failed and stopped. */
  const queue = $derived(
    downloads.list
      .filter((d) => d.status !== "done")
      .sort((a, b) => rank(a) - rank(b) || a.position - b.position),
  );
  const pendingIds = $derived(queue.filter((d) => d.status === "pending").map((d) => d.id));
  /** What each "all" control would act on; a control is disabled while it has nothing to do. */
  const pausable = $derived(bulkTargets(queue, "pause"));
  const resumable = $derived(bulkTargets(queue, "resume"));
  const retryable = $derived(bulkTargets(queue, "retry"));
  const stoppable = $derived(bulkTargets(queue, "cancel"));
  const clearable = $derived(bulkTargets(queue, "clear"));
  /** Finished, by title, newest title first. */
  const finished = $derived.by(() => {
    const groups = new Map<string, { items: Download[]; updated: number }>();
    for (const d of downloads.list) {
      if (d.status !== "done") continue;
      const key = `${d.provider}\n${d.url}`;
      const group = groups.get(key);
      if (!group) groups.set(key, { items: [d], updated: d.updated });
      else {
        group.items.push(d);
        group.updated = Math.max(group.updated, d.updated);
      }
    }
    return [...groups.values()]
      .sort((a, b) => b.updated - a.updated)
      .map(({ items }) =>
        items.sort(
          (a, b) => (a.season ?? 0) - (b.season ?? 0) || (a.episode ?? 0) - (b.episode ?? 0),
        ),
      );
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
    void guard(rowKey(d), () =>
      downloads.reorder([d.id, ...pendingIds.filter((id) => id !== d.id)]),
    );
  }

  /** Selection mode: rows get checkboxes and a bar offers actions on the ticked ones. */
  let selecting = $state(false);
  const selected = new SvelteSet<number>();
  const all = $derived([...queue, ...finished.flat()]);
  const chosen = $derived(all.filter((d) => selected.has(d.id)));
  const chosenDone = $derived(chosen.filter((d) => d.status === "done"));
  const chosenPausable = $derived(bulkTargets(chosen, "pause"));
  const chosenResumable = $derived(bulkTargets(chosen, "resume"));
  const chosenRetryable = $derived(bulkTargets(chosen, "retry"));
  const chosenStoppable = $derived(bulkTargets(chosen, "cancel"));
  const chosenClearable = $derived(bulkTargets(chosen, "clear"));

  // Rows that disappear (finished elsewhere, removed, cleared) drop out of the selection.
  $effect(() => {
    // The button that leaves selection mode is hidden once the list is empty.
    if (downloads.loaded && !all.length) selecting = false;
    const ids = new Set(all.map((d) => d.id));
    for (const id of selected) if (!ids.has(id)) selected.delete(id);
  });
  function toggleSelecting() {
    selecting = !selecting;
    selected.clear();
  }
  function pick(d: Download, on: boolean) {
    if (on) selected.add(d.id);
    else selected.delete(d.id);
  }
  function selectAll() {
    for (const d of all) selected.add(d.id);
  }
  /** Includes the title, which a bare "S1 E2" doesn't say. */
  const pickLabel = (d: Download) =>
    d.episode != null ? `${d.title}, ${downloadLabel(d)}` : downloadLabel(d);
  /** Clearing asks only when something saved would be deleted, like "Clear failed". */
  function clearChosen() {
    if (chosenClearable.some((d) => d.bytesDone > 0)) askAll(chosenClearable, "clearAll", true);
    else void bulk("clear", chosenClearable);
  }
  function onKeydown(e: KeyboardEvent) {
    if (e.key === "Escape" && selecting && !pending && !e.defaultPrevented) toggleSelecting();
  }

  /**
   * What the dialog is asking about: delete a finished one, stop and delete a running one, remove a failed one, or the
   * same for every download in `targets` (stop them all, or clear the failed and stopped ones).
   */
  type Pending =
    | { d: Download; kind: "delete" | "cancel" | "remove" }
    | { targets: Download[]; kind: "cancelAll" | "clearAll"; selection?: boolean }
    | { targets: Download[]; kind: "deleteAll"; title?: string };
  let pending = $state<Pending | null>(null);
  let working = $state(false);
  const busy = $derived(offline || inflight.has("bulk") || working);
  let dialog: HTMLDialogElement;
  /** Renders the question before opening, so the focus doesn't land on a node that is then replaced; starts on Cancel. */
  async function open(p: Pending) {
    pending = p;
    await tick();
    dialog.showModal();
    dialog.querySelector<HTMLElement>(".dialog-actions .btn")?.focus();
  }
  function ask(d: Download, kind: "delete" | "cancel" | "remove") {
    void open({ d, kind });
  }
  function askAll(targets: Download[], kind: "cancelAll" | "clearAll", selection = false) {
    void open({ targets, kind, selection });
  }
  function askDeleteAll(items: Download[], title: string | undefined = items[0].title) {
    void open({ targets: items, kind: "deleteAll", title });
  }
  /** Clearing asks only when something saved would be deleted; an empty failed row can go without asking. */
  function clearFailed() {
    if (clearable.some((d) => d.bytesDone > 0)) askAll(clearable, "clearAll");
    else void bulk("clear", clearable);
  }
  /** A failed or stopped row with nothing on disk can go without asking. */
  function removeRow(d: Download) {
    if (d.bytesDone > 0) ask(d, "remove");
    else void guard(rowKey(d), () => downloads.remove(d, true));
  }
  /** Stays open and can be retried when the server refuses; ignores clicks while one is in flight. */
  async function confirm(files: boolean) {
    if (!pending || working) return;
    const p = pending;
    working = true;
    try {
      const ok =
        "targets" in p
          ? p.kind === "deleteAll"
            ? await downloads.removeMany(p.targets, files)
            : await downloads.bulk(p.kind === "cancelAll" ? "cancel" : "clear", p.targets)
          : p.kind === "cancel"
            ? await downloads.action(p.d, "cancel")
            : await downloads.remove(p.d, files);
      // The dialog may have been closed and reopened with another question meanwhile.
      if (ok && pending === p) dialog.close();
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

  {#if offline && downloads.loaded}
    <div class="notice" role="status">
      <CircleAlert size={18} strokeWidth={1.8} aria-hidden="true" />
      <span>Lost the connection to the server. Reconnecting…</span>
    </div>
  {/if}

  {#if downloads.tools && !downloads.available}
    <div class="notice" role="status">
      <CircleAlert size={18} strokeWidth={1.8} aria-hidden="true" />
      <span>{downloads.unavailableReason}</span>
      <button class="btn" onclick={() => downloads.refreshTools()}>Re-check</button>
    </div>
  {/if}

  {#if queue.length || finished.length}
    <div class="page-tools">
      <button class="btn" aria-pressed={selecting} onclick={toggleSelecting}>
        <ListChecks size={18} strokeWidth={1.8} aria-hidden="true" />
        {selecting ? "Done selecting" : "Select"}
      </button>
    </div>
  {/if}

  {#if queue.length}
    <div class="section-head">
      <h2 class="section-title">In progress <span class="muted">{queue.length}</span></h2>
      <div class="toolbar" role="group" aria-label="All downloads in progress">
        <button
          class="btn"
          disabled={offline || !pausable.length}
          onclick={() => bulk("pause", pausable)}
        >
          <Pause size={18} strokeWidth={1.8} aria-hidden="true" /> Pause all
        </button>
        <button
          class="btn"
          disabled={offline || !resumable.length}
          onclick={() => bulk("resume", resumable)}
        >
          <Play size={18} strokeWidth={1.8} aria-hidden="true" /> Resume all
        </button>
        <button
          class="btn"
          disabled={offline || !retryable.length}
          onclick={() => bulk("retry", retryable)}
        >
          <RotateCw size={18} strokeWidth={1.8} aria-hidden="true" /> Retry failed
        </button>
        <button class="btn" disabled={offline || !clearable.length} onclick={clearFailed}>
          <Trash2 size={18} strokeWidth={1.8} aria-hidden="true" /> Clear failed
        </button>
        <button
          class="btn danger"
          disabled={offline || !stoppable.length}
          onclick={() => askAll(stoppable, "cancelAll")}
        >
          <X size={18} strokeWidth={1.8} aria-hidden="true" /> Stop all
        </button>
      </div>
    </div>
    <ul class="rows">
      {#each queue as d (d.id)}
        {@const fraction = downloadFraction(d)}
        {@const main = primary(d)}
        {@const removable = d.status === "stopped" || d.status === "failed"}
        <li class={["row", d.status, { picked: selecting && selected.has(d.id) }]}>
          {#if selecting}
            <label class="pick">
              <input
                type="checkbox"
                checked={selected.has(d.id)}
                onchange={(e) => pick(d, e.currentTarget.checked)}
                aria-label={pickLabel(d)}
              />
            </label>
          {/if}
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
            <span class="status" title={d.status === "failed" ? statusLine(d) : undefined}
              >{statusLine(d)}</span
            >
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
          {#if !selecting}<div class="actions">
              {#if d.status === "pending" && pendingIds[0] !== d.id}
                <button
                  class="icon"
                  disabled={offline}
                  onclick={() => first(d)}
                  aria-label="Download {downloadLabel(d)} next"
                  title="Download next"
                  ><ArrowUp size={18} strokeWidth={1.8} aria-hidden="true" /></button
                >
              {/if}
              <button
                class="icon"
                disabled={offline}
                onclick={() => guard(rowKey(d), () => downloads.action(d, main.action))}
                aria-label="{main.label} {downloadLabel(d)}"
                title={main.label}
                ><main.Icon size={18} strokeWidth={1.8} aria-hidden="true" /></button
              >
              <button
                class="icon"
                disabled={offline}
                onclick={() => (removable ? removeRow(d) : ask(d, "cancel"))}
                aria-label={removable
                  ? `Remove ${downloadLabel(d)}`
                  : `Stop ${downloadLabel(d)} and delete what it has`}
                title={removable ? "Remove" : "Stop and delete"}
                ><X size={18} strokeWidth={1.8} aria-hidden="true" /></button
              >
            </div>{/if}
        </li>
      {/each}
    </ul>
  {/if}

  {#if finished.length}
    <h2 class="section-title">Downloaded</h2>
    {#each finished as items (items[0].provider + items[0].url)}
      {@const head = items[0]}
      <section class="group" aria-label={head.title}>
        <div class="group-bar">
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
          {#if items.length > 1 && !selecting}
            <button class="btn danger" disabled={offline} onclick={() => askDeleteAll(items)}>
              <Trash2 size={18} strokeWidth={1.8} aria-hidden="true" /> Delete all
            </button>
          {/if}
        </div>
        <ul class="rows">
          {#each items as d (d.id)}
            <li class={["row", "done", { picked: selecting && selected.has(d.id) }]}>
              {#if selecting}
                <label class="pick">
                  <input
                    type="checkbox"
                    checked={selected.has(d.id)}
                    onchange={(e) => pick(d, e.currentTarget.checked)}
                    aria-label={pickLabel(d)}
                  />
                </label>
              {/if}
              <div class="text">
                <span class="label strong">{downloadLabel(d)}</span>
                <span class="status"
                  >{downloadStatusText(d)}{d.fileName ? ` · ${d.fileName}` : ""}</span
                >
              </div>
              {#if !selecting}<div class="actions">
                  <button
                    class="icon"
                    disabled={offline}
                    onclick={() => play(d)}
                    aria-label="Play {downloadLabel(d)}"
                    title="Play"><Play size={18} strokeWidth={1.8} aria-hidden="true" /></button
                  >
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
                    disabled={offline}
                    onclick={() => ask(d, "delete")}
                    aria-label="Delete {downloadLabel(d)}"
                    title="Delete"><Trash2 size={18} strokeWidth={1.8} aria-hidden="true" /></button
                  >
                </div>{/if}
            </li>
          {/each}
        </ul>
      </section>
    {/each}
  {/if}

  {#if !downloads.loaded && !queue.length && !finished.length}
    {#if offline}
      <div class="notice loading" role="alert">
        <CircleAlert size={18} strokeWidth={1.8} aria-hidden="true" />
        <span>Couldn't reach the server to load downloads.</span>
        <button class="btn" onclick={() => downloads.reconnect()}>Retry</button>
      </div>
    {:else}
      <p class="muted loading" role="status">Loading downloads…</p>
    {/if}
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

  {#if selecting}
    <div
      class={["select-bar", { "with-bar": player.active }]}
      role="toolbar"
      aria-label="Selected downloads"
    >
      <span class="count" role="status">{chosen.length} selected</span>
      <div class="bar-actions">
        <button class="btn" disabled={chosen.length === all.length} onclick={selectAll}>
          Select all
        </button>
        <button class="btn" disabled={!chosen.length} onclick={() => selected.clear()}>
          Clear selection
        </button>
        {#if chosenPausable.length}
          <button class="btn" disabled={busy} onclick={() => bulk("pause", chosenPausable)}>
            <Pause size={18} strokeWidth={1.8} aria-hidden="true" /> Pause
          </button>
        {/if}
        {#if chosenResumable.length}
          <button class="btn" disabled={busy} onclick={() => bulk("resume", chosenResumable)}>
            <Play size={18} strokeWidth={1.8} aria-hidden="true" /> Resume
          </button>
        {/if}
        {#if chosenRetryable.length}
          <button class="btn" disabled={busy} onclick={() => bulk("retry", chosenRetryable)}>
            <RotateCw size={18} strokeWidth={1.8} aria-hidden="true" /> Retry
          </button>
        {/if}
        {#if chosenClearable.length}
          <button class="btn" disabled={busy} onclick={clearChosen}>
            <Trash2 size={18} strokeWidth={1.8} aria-hidden="true" /> Remove
          </button>
        {/if}
        {#if chosenStoppable.length}
          <button
            class="btn danger"
            disabled={busy}
            onclick={() => askAll(chosenStoppable, "cancelAll", true)}
          >
            <X size={18} strokeWidth={1.8} aria-hidden="true" /> Stop
          </button>
        {/if}
        {#if chosenDone.length}
          <button
            class="btn danger"
            disabled={busy}
            onclick={() => askDeleteAll(chosenDone, undefined)}
          >
            <Trash2 size={18} strokeWidth={1.8} aria-hidden="true" /> Delete
          </button>
        {/if}
      </div>
    </div>
  {/if}
</div>

<svelte:window onkeydown={onKeydown} />

<dialog
  bind:this={dialog}
  class="delete-dialog"
  aria-labelledby="delete-title"
  oncancel={(e) => {
    if (working) e.preventDefault();
  }}
  onclose={() => (pending = null)}
>
  {#if pending?.kind === "deleteAll"}
    <h2 id="delete-title">
      {#if pending.title}Delete all {pending.targets.length} downloads of {pending.title}?{:else}Delete
        {pending.targets.length} download{pending.targets.length === 1 ? "" : "s"}?{/if}
    </h2>
    <p>
      Delete the videos and their subtitles from the server, or only remove them from this list and
      keep the files.
    </p>
    <div class="dialog-actions">
      <button class="btn" disabled={working} onclick={() => dialog.close()}>Cancel</button>
      <button class="btn" disabled={working} onclick={() => confirm(false)}>Keep files</button>
      <button class="btn danger" disabled={working} onclick={() => confirm(true)}
        >Delete files</button
      >
    </div>
  {:else if pending?.kind === "cancelAll"}
    <h2 id="delete-title">
      Stop {pending.targets.length} download{pending.targets.length === 1 ? "" : "s"}?
    </h2>
    <p>
      {pending.selection
        ? "The selected downloads that are running, waiting or paused stop"
        : "Everything that is running, waiting or paused stops"}, and what it has saved so far is
      deleted from the server. Finished downloads are not touched.
    </p>
    <div class="dialog-actions">
      <button class="btn" disabled={working} onclick={() => dialog.close()}>Keep downloading</button
      >
      <button class="btn danger" disabled={working} onclick={() => confirm(true)}
        >{pending.selection ? "Stop and delete" : "Stop all and delete"}</button
      >
    </div>
  {:else if pending?.kind === "clearAll"}
    <h2 id="delete-title">
      Remove {pending.targets.length} failed or stopped download{pending.targets.length === 1
        ? ""
        : "s"}?
    </h2>
    <p>
      They are removed from this list and the parts that were saved are deleted from the server.
    </p>
    <div class="dialog-actions">
      <button class="btn" disabled={working} onclick={() => dialog.close()}>Cancel</button>
      <button class="btn danger" disabled={working} onclick={() => confirm(true)}>Remove</button>
    </div>
  {:else if pending?.kind === "cancel"}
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
    <h2 id="delete-title">
      Delete {pending && "d" in pending ? downloadLabel(pending.d) : "download"}?
    </h2>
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
  .notice .btn {
    margin-left: auto;
    flex-shrink: 0;
  }
  .page-tools {
    display: flex;
    justify-content: flex-end;
    margin-top: 24px;
  }
  .page-tools + .section-head {
    margin-top: 8px;
  }
  .page-tools + .section-title {
    margin-top: 8px;
  }
  .section-head {
    display: flex;
    flex-wrap: wrap;
    align-items: center;
    justify-content: space-between;
    gap: 8px 16px;
    margin: 32px 0 16px;
  }
  .section-head .section-title {
    margin: 0;
  }
  .toolbar {
    display: flex;
    flex-wrap: wrap;
    gap: 8px;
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
    display: -webkit-box;
    -webkit-box-orient: vertical;
    -webkit-line-clamp: 2;
    line-clamp: 2;
    overflow: hidden;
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
  .row.picked {
    background: var(--surface-2);
  }
  .pick {
    display: grid;
    place-items: center;
    flex-shrink: 0;
    width: 44px;
    height: 44px;
    margin: -6px 0 -6px -8px;
    cursor: pointer;
  }
  .pick input {
    width: 20px;
    height: 20px;
    margin: 0;
    accent-color: var(--accent);
    cursor: pointer;
  }
  .select-bar {
    position: sticky;
    bottom: calc(var(--nav-h) + var(--safe-b) + 8px);
    z-index: 35;
    display: flex;
    flex-wrap: wrap;
    align-items: center;
    gap: 8px 16px;
    margin-top: 16px;
    padding: 10px 12px;
    border: 1px solid var(--line);
    border-radius: var(--radius);
    background: var(--surface-2);
    box-shadow: 0 8px 24px rgb(0 0 0 / 0.45);
  }
  .select-bar.with-bar {
    bottom: calc(var(--nav-h) + var(--bar-h) + var(--safe-b) + 16px);
  }
  .select-bar .count {
    font-size: 14px;
    font-weight: 650;
    font-variant-numeric: tabular-nums;
  }
  .bar-actions {
    display: flex;
    flex-wrap: wrap;
    gap: 8px;
    margin-left: auto;
  }
  @media (min-width: 900px) {
    .select-bar {
      bottom: 16px;
    }
    .select-bar.with-bar {
      bottom: calc(var(--bar-h) + 24px);
    }
  }
  .group {
    margin-bottom: 24px;
  }
  .group-bar {
    display: flex;
    align-items: center;
    justify-content: space-between;
    gap: 12px;
    margin-bottom: 8px;
  }
  .group-head {
    display: flex;
    align-items: center;
    gap: 12px;
    min-width: 0;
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
