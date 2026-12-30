<script module lang="ts">
  import { SvelteSet } from "svelte/reactivity";

  /** The titles whose episodes are shown, by provider and address. Kept while the app is open, for coming back to it. */
  const expanded = new SvelteSet<string>();
</script>

<script lang="ts">
  import { goto } from "$app/navigation";
  import { api, titleHref } from "#lib/api";
  import ActionMenu from "#lib/components/ActionMenu.svelte";
  import {
    ACTIVE,
    bulkActions,
    bulkTargets,
    downloadFraction,
    downloadLabel,
    downloads,
    downloadStatusText,
    formatBytes,
    linkName,
    type Question,
    queueTitle,
    rowLabel,
    stillAsked,
  } from "#lib/downloads.svelte";
  import { player } from "#lib/player.svelte";
  import { sources } from "#lib/sources.svelte";
  import type { Download } from "#lib/types";
  import {
    ArrowUp,
    ChevronDown,
    CircleAlert,
    Download as DownloadIcon,
    Film,
    Info,
    ListChecks,
    Pause,
    Play,
    RotateCw,
    Trash2,
    X,
  } from "@lucide/svelte";
  import { onMount, tick } from "svelte";
  import { prefersReducedMotion } from "svelte/motion";
  import { MediaQuery } from "svelte/reactivity";
  import { slide } from "svelte/transition";

  /** Phones have room for two buttons beside an unfinished download and one beside a finished one; "…" has the others. */
  const compact = new MediaQuery("max-width: 599px");

  onMount(() => {
    // The server looks whether the finished files are still there when it is asked for the list, and the menu's badge can
    // have had the stream open for hours.
    if (downloads.loaded) void downloads.refresh();
    return downloads.useWhileVisible();
  });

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

  /** The button that pauses, resumes or retries a row. */
  function primary(d: Download) {
    if (ACTIVE.has(d.status)) return { action: "pause", label: "Pause", Icon: Pause } as const;
    if (d.status === "paused") return { action: "resume", label: "Resume", Icon: Play } as const;
    if (d.status === "failed" || d.status === "stopped")
      return { action: "retry", label: "Retry download:", Icon: RotateCw } as const;
    return null;
  }

  /** Still to finish, in queue order: running and waiting first, then paused, failed and stopped. */
  const queue = $derived(
    downloads.list
      .filter((d) => d.status !== "done")
      .sort((a, b) => rank(a) - rank(b) || a.position - b.position),
  );
  const pendingIds = $derived(queue.filter((d) => d.status === "pending").map((d) => d.id));
  const BULK = {
    pause: { label: "Pause all", icon: Pause },
    resume: { label: "Resume all", icon: Play },
    retry: { label: "Retry failed", icon: RotateCw },
    clear: { label: "Clear failed", icon: Trash2 },
    cancel: { label: "Stop all", icon: X },
  };
  /** The "all" controls that have something to do right now. */
  const bulkItems = $derived(
    bulkActions(queue).map(({ action, targets }) => ({
      ...BULK[action],
      danger: action === "cancel",
      disabled: offline,
      onclick: () => {
        if (action === "cancel") askAll(targets, "cancelAll");
        else if (action === "clear") clearFailed(targets);
        else void bulk(action, targets);
      },
    })),
  );
  /** Finished, by title, newest title first. */
  const finished = $derived.by(() => {
    const groups = new Map<string, { items: Download[]; updated: number }>();
    for (const d of downloads.list) {
      if (d.status !== "done") continue;
      const key = groupKey(d);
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

  /** Joined so that a line breaks between the parts and not inside "3 min left"; a long name may still break. */
  const joined = (parts: (string | false)[]) =>
    parts
      .filter((p) => p !== false && p !== "")
      .map((p) => (String(p).length > 14 ? p : String(p).replaceAll(" ", "\u00a0")))
      .join("\u00a0· ");
  /** The status, and the link it is using. */
  function statusLine(d: Download) {
    const status = downloadStatusText(d);
    // An error is a sentence: it wraps like one.
    if (d.status === "failed" || d.error) return status;
    return joined([...status.split(" · "), linkName(d)]);
  }
  /** Rows that have a progress bar. */
  const hasBar = (d: Download) =>
    d.status === "downloading" || d.status === "paused" || d.status === "resolving";
  /** A finished row: its size and the source it came from, or that the file is gone. */
  const savedLine = (d: Download, provider = "") =>
    d.missing
      ? downloadStatusText(d)
      : joined([d.bytesDone > 0 && formatBytes(d.bytesDone), linkName(d), provider]) ||
        "Downloaded";
  const sizeOf = (items: Download[]) =>
    items.reduce((sum, d) => sum + (d.missing ? 0 : d.bytesDone), 0);
  /** Under the name of a title with several downloads. */
  function groupLine(items: Download[]) {
    const size = sizeOf(items);
    const what = items.every((d) => d.episode != null) ? "episodes" : "videos";
    return joined([`${items.length} ${what}`, size > 0 && formatBytes(size), items[0].provider]);
  }
  const groupKey = (d: Download) => `${d.provider}\n${d.url}`;
  function toggleGroup(key: string) {
    if (!expanded.delete(key)) expanded.add(key);
  }
  const savedSize = $derived(sizeOf(finished.flat()));
  function again(d: Download) {
    void guard(rowKey(d), () =>
      downloads.start({ provider: d.provider, url: d.url, data: d.data }),
    );
  }

  /** What pressing a finished download does (see `mainIcon`). */
  const mainAction = (d: Download) => (d.missing ? again(d) : play(d));
  const mainOff = (d: Download) => offline || (!!d.missing && !downloads.available);
  const mainLabel = (d: Download) =>
    d.missing ? `Download ${downloadLabel(d)} again` : `Play ${downloadLabel(d)}`;
  const mainTitle = (d: Download) =>
    !d.missing ? "Play" : downloads.available ? "Download again" : downloads.unavailableReason;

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
  let container: HTMLDivElement;
  /** The button pressed can disappear with the mode, so focus moves on to what replaces it. */
  async function toggleSelecting() {
    selecting = !selecting;
    selected.clear();
    await tick();
    const toggle = container.querySelector<HTMLElement>(".select-toggle");
    if (!selecting) toggle?.focus({ preventScroll: true });
    else if (!toggle?.getClientRects().length)
      container.querySelector<HTMLElement>(".pick input")?.focus({ preventScroll: true });
  }
  function pick(d: Download, on: boolean) {
    if (on) selected.add(d.id);
    else selected.delete(d.id);
  }
  function pickAll(items: Download[], on: boolean) {
    for (const d of items) pick(d, on);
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
    | { d: Download; kind: Question }
    | { targets: Download[]; kind: "cancelAll" | "clearAll"; selection?: boolean }
    | { targets: Download[]; kind: "deleteAll"; title?: string };
  const EACH = { deleteAll: "delete", cancelAll: "cancel", clearAll: "remove" } as const;
  let pending = $state<Pending | null>(null);
  let working = $state(false);
  /** Why the last answer didn't go through. Said in the dialog: a toast is dimmed and out of reach behind it. */
  let failure = $state("");
  /** How many "Stop all" would stop now; more may have been queued since it was asked. */
  const stoppable = $derived(bulkTargets(downloads.list, "cancel"));
  /**
   * What answering the question about several downloads acts on: those it still fits, or for "Stop all" whatever could be
   * stopped now. While that is being done they stay as they were.
   */
  const asked = $derived.by(() => {
    if (!pending || !("targets" in pending)) return [];
    if (working) return pending.targets;
    if (pending.kind === "cancelAll" && !pending.selection) return stoppable;
    return stillAsked(EACH[pending.kind], pending.targets, downloads.list);
  });
  const busy = $derived(offline || inflight.has("bulk") || working);
  let dialog: HTMLDialogElement;
  /** Renders the question before opening, so the focus doesn't land on a node that is then replaced; starts on Cancel. */
  async function open(p: Pending) {
    pending = p;
    failure = "";
    await tick();
    dialog.showModal();
    dialog.querySelector<HTMLElement>(".dialog-actions .btn")?.focus();
  }
  function ask(d: Download, kind: Question) {
    void open({ d, kind });
  }
  function askAll(targets: Download[], kind: "cancelAll" | "clearAll", selection = false) {
    void open({ targets, kind, selection });
  }
  /** With a `title`, these are all of its downloads; without one, just the ones picked. */
  function askDeleteAll(items: Download[], title?: string) {
    void open({ targets: items, kind: "deleteAll", title });
  }
  /** Clearing asks only when something saved would be deleted; an empty failed row can go without asking. */
  function clearFailed(targets: Download[]) {
    if (targets.some((d) => d.bytesDone > 0)) askAll(targets, "clearAll");
    else void bulk("clear", targets);
  }
  /** A failed or stopped row with nothing on disk can go without asking. If it has moved on since, it stays. */
  function removeRow(d: Download) {
    if (d.bytesDone > 0) ask(d, "remove");
    else void guard(rowKey(d), () => downloads.answer("remove", d, true));
  }
  // Rows can move on while a question about them is open (retried and finished on another device), and then the answer
  // would do something else than was asked.
  $effect(() => {
    if (!pending || working) return;
    const left =
      "targets" in pending ? asked : stillAsked(pending.kind, [pending.d], downloads.list);
    if (!left.length) dialog.close();
  });
  /** Stays open and can be retried when the server refuses; ignores clicks while one is in flight. */
  async function confirm(files: boolean) {
    if (!pending || working) return;
    const p = pending;
    const targets = asked;
    if ("targets" in p) p.targets = targets;
    working = true;
    failure = "";
    const report = (e: unknown) => {
      if (pending === p) failure = e instanceof Error ? e.message : String(e);
    };
    try {
      const ok =
        "targets" in p
          ? p.kind === "deleteAll"
            ? await downloads.removeMany(targets, files, report)
            : await downloads.bulk(p.kind === "clearAll" ? "clear" : "cancel", targets, report)
          : await downloads.answer(p.kind, p.d, files, report);
      // The dialog may have been closed and reopened with another question meanwhile.
      if (ok && pending === p) dialog.close();
    } finally {
      working = false;
    }
  }
</script>

{#snippet sectionHead(title: string, note: string)}
  <div class="section-head">
    <h2 class="section-title">{title} <span class="muted">{note}</span></h2>
    <div class="tools">
      <button
        class={["select-toggle", { on: selecting }]}
        aria-pressed={selecting}
        onclick={toggleSelecting}
      >
        <ListChecks size={18} strokeWidth={1.8} aria-hidden="true" />
        {selecting ? "Done selecting" : "Select"}
      </button>
      {#if !selecting && bulkItems.length}
        <ActionMenu quiet label="Actions for all unfinished downloads" items={bulkItems} />
      {/if}
    </div>
  </div>
{/snippet}

{#snippet art(src: string | null | undefined)}
  {#if src}<img class="art" {src} alt="" loading="lazy" referrerpolicy="no-referrer" />
  {:else}<span class="art" aria-hidden="true"><Film size={20} strokeWidth={1.8} /></span>{/if}
{/snippet}

{#snippet picker(d: Download)}
  <label class="pick">
    <input
      type="checkbox"
      checked={selected.has(d.id)}
      onchange={(e) => pick(d, e.currentTarget.checked)}
      aria-label={pickLabel(d)}
    />
  </label>
{/snippet}

<!-- What a finished download does when it is pressed: it plays, or is downloaded again when its file is gone. -->
{#snippet mainIcon(d: Download)}
  <span class="play">
    {#if d.missing}<RotateCw size={16} strokeWidth={1.8} aria-hidden="true" />
    {:else}<Play size={16} fill="currentColor" strokeWidth={1.8} aria-hidden="true" />{/if}
  </span>
{/snippet}

{#snippet savedActions(d: Download)}
  {#if !selecting}
    <div class="actions">
      {#if d.missing}
        {@render deleteButton(d)}
      {:else if compact.current}
        <ActionMenu
          quiet
          label="More actions for {pickLabel(d)}"
          items={[
            {
              label: "Save to this device",
              icon: DownloadIcon,
              file: api.downloadFileUrl(d.id, true),
            },
            {
              label: "Delete",
              icon: Trash2,
              danger: true,
              disabled: offline,
              onclick: () => ask(d, "delete"),
            },
          ]}
        />
      {:else}
        <a
          class="icon"
          href={api.downloadFileUrl(d.id, true)}
          download
          data-sveltekit-reload
          aria-label="Save {downloadLabel(d)} to this device"
          title="Save to this device"
          ><DownloadIcon size={18} strokeWidth={1.8} aria-hidden="true" /></a
        >
        {@render deleteButton(d)}
      {/if}
    </div>
  {/if}
{/snippet}

{#snippet groupText(items: Download[])}
  {@const gone = items.filter((d) => d.missing).length}
  <span class="title">{items[0].title}</span>
  <span class="status">{groupLine(items)}</span>
  {#if gone}<span class="status gone">{gone} no longer on the server</span>{/if}
{/snippet}

{#snippet episodeText(d: Download)}
  <span class="label strong">{rowLabel(d)}</span>
  <span class={["status", { gone: d.missing }]}>{savedLine(d)}</span>
{/snippet}

{#snippet deleteButton(d: Download)}
  <button
    class="icon"
    disabled={offline}
    onclick={() => ask(d, "delete")}
    aria-label="Delete {downloadLabel(d)}"
    title="Delete"><Trash2 size={18} strokeWidth={1.8} aria-hidden="true" /></button
  >
{/snippet}

<!-- How far a download is, or why it failed, in the column beside the artwork, or `below` the whole row where a phone has
no room there. -->
{#snippet progress(d: Download, below: boolean)}
  {@const fraction = downloadFraction(d)}
  <!-- Numbers that change never wrap, so the row keeps its height. Below the row, the link's name is left out: it is
  beside the artwork. -->
  <span class={["status", { clip: d.status === "downloading", failure: d.status === "failed" }]}
    >{below ? downloadStatusText(d) : statusLine(d)}</span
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
      ><span style:width={fraction != null ? `${fraction * 100}%` : undefined}></span></span
    >
  {/if}
{/snippet}

<div class="page downloads" bind:this={container}>
  <div class="page-heading">
    <h1 class="page-title">Downloads</h1>
    <p>Saved on the server. You can close this page.</p>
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
      <button
        class="btn"
        onclick={() => downloads.recheckTools()}
        disabled={downloads.checking}
        aria-busy={downloads.checking}>{downloads.checking ? "Checking…" : "Re-check"}</button
      >
    </div>
  {/if}

  {#if queue.length}
    {@render sectionHead(queueTitle(queue), String(queue.length))}
    <ul class="rows-card">
      {#each queue as d (d.id)}
        {@const main = primary(d)}
        {@const canGoFirst = d.status === "pending" && pendingIds[0] !== d.id}
        {@const removable = d.status === "stopped" || d.status === "failed"}
        {@const below = compact.current && (hasBar(d) || d.status === "failed")}
        <li class={["row", d.status, { split: below, picked: selecting && selected.has(d.id) }]}>
          <div class="lead">
            {@render art(d.poster)}
            {#if selecting}{@render picker(d)}{/if}
          </div>
          <div class="text">
            <a class="names" href={titleHref(d.provider, d.url)}>
              <span class="title">{d.title}</span>
              <span class="label">{rowLabel(d)}</span>
            </a>
            {#if !below}{@render progress(d, false)}
            {:else if linkName(d)}<span class="status clip">{linkName(d)}</span>{/if}
          </div>
          {#if !selecting}<div class="actions">
              {#if canGoFirst && !compact.current}
                <button
                  class="icon"
                  disabled={offline}
                  onclick={() => first(d)}
                  aria-label="Download {downloadLabel(d)} next"
                  title="Download next"
                  ><ArrowUp size={18} strokeWidth={1.8} aria-hidden="true" /></button
                >
              {/if}
              {#if main}
                <button
                  class="icon"
                  disabled={offline}
                  onclick={() => guard(rowKey(d), () => downloads.action(d, main.action))}
                  aria-label="{main.label} {downloadLabel(d)}"
                  title={main.action === "retry" ? "Retry download" : main.label}
                  ><main.Icon size={18} strokeWidth={1.8} aria-hidden="true" /></button
                >
              {/if}
              {#if canGoFirst && compact.current}
                <ActionMenu
                  quiet
                  label="More actions for {pickLabel(d)}"
                  items={[
                    {
                      label: "Download next",
                      icon: ArrowUp,
                      disabled: offline,
                      onclick: () => first(d),
                    },
                    {
                      label: "Stop and delete",
                      icon: X,
                      danger: true,
                      disabled: offline,
                      onclick: () => ask(d, "cancel"),
                    },
                  ]}
                />
              {:else}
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
              {/if}
            </div>{/if}
          {#if below}<div class="below">{@render progress(d, true)}</div>{/if}
        </li>
      {/each}
    </ul>
  {/if}

  {#if finished.length}
    {@const size = savedSize > 0 ? formatBytes(savedSize) : ""}
    {#if queue.length}
      <h2 class="section-title">Downloaded <span class="muted">{size}</span></h2>
    {:else}
      {@render sectionHead("Downloaded", size)}
    {/if}
    <div class="saved">
      {#each finished as items (groupKey(items[0]))}
        {@const head = items[0]}
        {@const single = items.length === 1}
        {@const key = groupKey(head)}
        {@const open = expanded.has(key)}
        {@const picks = items.filter((d) => selected.has(d.id)).length}
        <section class="rows-card" aria-label={head.title}>
          {#if single}
            <div class={["row", { picked: selecting && picks }]}>
              {#if selecting}
                <div class="lead">{@render art(head.poster)}{@render picker(head)}</div>
              {:else}
                <button
                  class="lead"
                  disabled={mainOff(head)}
                  onclick={() => mainAction(head)}
                  aria-label={mainLabel(head)}
                  title={mainTitle(head)}>{@render art(head.poster)}{@render mainIcon(head)}</button
                >
              {/if}
              <a class="text names" href={titleHref(head.provider, head.url)}>
                <span class="title">{head.title}</span>
                {#if rowLabel(head) !== "Movie"}<span class="label">{rowLabel(head)}</span>{/if}
                <span class={["status", { gone: head.missing }]}
                  >{savedLine(head, head.provider)}</span
                >
              </a>
              {@render savedActions(head)}
            </div>
          {:else}
            <div class={["row", { picked: selecting && picks === items.length }]}>
              {#if selecting}
                <div class="lead">
                  {@render art(head.poster)}
                  <label class="pick">
                    <input
                      type="checkbox"
                      checked={picks === items.length}
                      indeterminate={picks > 0 && picks < items.length}
                      onchange={(e) => pickAll(items, e.currentTarget.checked)}
                      aria-label="All {items.length} downloads of {head.title}"
                    />
                  </label>
                </div>
              {/if}
              {#if selecting}
                <div class="text">{@render groupText(items)}</div>
                <!-- Pressing the rest of the row picks the title, so here the arrow is a button of its own. -->
                <button
                  class="icon arrow"
                  aria-expanded={open}
                  onclick={() => toggleGroup(key)}
                  aria-label="Downloads of {head.title}"
                  title={open ? "Hide" : "Show"}
                  ><ChevronDown size={20} strokeWidth={1.8} aria-hidden="true" /></button
                >
              {:else}
                <a
                  class="lead poster"
                  href={titleHref(head.provider, head.url)}
                  aria-label="Open {head.title}"
                  title="Open title page">{@render art(head.poster)}</a
                >
                <button class="group-head" aria-expanded={open} onclick={() => toggleGroup(key)}>
                  <span class="text">{@render groupText(items)}</span>
                  <span class="arrow"
                    ><ChevronDown size={20} strokeWidth={1.8} aria-hidden="true" /></span
                  >
                </button>
                <ActionMenu
                  quiet
                  label="More actions for {head.title}"
                  items={[
                    {
                      label: "Open title page",
                      icon: Info,
                      onclick: () => void goto(titleHref(head.provider, head.url)),
                    },
                    {
                      label: `Delete all ${items.length}`,
                      icon: Trash2,
                      danger: true,
                      disabled: offline,
                      onclick: () => askDeleteAll(items, head.title),
                    },
                  ]}
                />
              {/if}
            </div>
            {#if open}
              <ul
                class="episodes"
                transition:slide={{ duration: prefersReducedMotion.current ? 0 : 200 }}
              >
                {#each items as d (d.id)}
                  <li class={["row", "episode", { picked: selecting && selected.has(d.id) }]}>
                    {#if selecting}
                      <div class="lead">{@render picker(d)}</div>
                      <div class="text">{@render episodeText(d)}</div>
                    {:else}
                      <button
                        class="episode-main"
                        disabled={mainOff(d)}
                        onclick={() => mainAction(d)}
                        aria-label="{mainLabel(d)}, {savedLine(d)}"
                        title={mainTitle(d)}
                      >
                        <span class="lead">{@render mainIcon(d)}</span>
                        <span class="text">{@render episodeText(d)}</span>
                      </button>
                    {/if}
                    {@render savedActions(d)}
                  </li>
                {/each}
              </ul>
            {/if}
          {/if}
        </section>
      {/each}
    </div>
  {/if}

  {#if !downloads.loaded && !queue.length && !finished.length}
    {#if offline}
      <div class="notice loading" role="alert">
        <CircleAlert size={18} strokeWidth={1.8} aria-hidden="true" />
        <span>Couldn't reach the server to load downloads.</span>
        <button class="btn" onclick={() => downloads.reconnect()}>Retry</button>
      </div>
    {:else}
      <div class="saved loading" role="status">
        <span class="sr-only">Loading downloads…</span>
        {#each { length: 3 }, i (i)}
          <div class="rows-card" aria-hidden="true">
            <div class="row">
              <span class="lead"><span class="art bone"></span></span>
              <span class="text"
                ><span class="bone line"></span><span class="bone line short"></span></span
              >
            </div>
          </div>
        {/each}
      </div>
    {/if}
  {:else if !queue.length && !finished.length}
    <div class="empty downloads-empty">
      <DownloadIcon size={32} strokeWidth={1.8} aria-hidden="true" />
      <h2>Nothing downloaded yet</h2>
      <p>
        Use the download button on an episode or a movie to save it on the server. Links are picked
        with your download profile in Settings.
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
      <div class="bar-head">
        <span class="count" role="status">{chosen.length} selected</span>
        <button
          class="btn"
          onclick={() => (chosen.length === all.length ? selected.clear() : selectAll())}
        >
          {chosen.length === all.length ? "Select none" : "Select all"}
        </button>
        <button class="btn" onclick={toggleSelecting}>Done</button>
      </div>
      {#if chosen.length}
        <div class="bar-actions">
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
            <button class="btn danger" disabled={busy} onclick={() => askDeleteAll(chosenDone)}>
              <Trash2 size={18} strokeWidth={1.8} aria-hidden="true" /> Delete
            </button>
          {/if}
        </div>
      {/if}
    </div>
  {/if}
</div>

<svelte:window onkeydown={onKeydown} />

<dialog
  bind:this={dialog}
  class="dialog delete-dialog"
  aria-labelledby="delete-title"
  oncancel={(e) => {
    if (working) e.preventDefault();
  }}
  onclose={() => (pending = null)}
>
  <div class="dialog-content">
    {#if pending?.kind === "deleteAll"}
      <h2 class="dialog-title" id="delete-title">
        {#if pending.title}Delete all {asked.length} downloads of {pending.title}?{:else}Delete
          {asked.length} download{asked.length === 1 ? "" : "s"}?{/if}
      </h2>
      <div class="dialog-body">
        <p>
          Delete the videos and their subtitles from the server, or only remove them from this list
          and keep the files.
        </p>
      </div>
      <div class="dialog-actions">
        <button class="btn" disabled={working} onclick={() => dialog.close()}>Cancel</button>
        <button class="btn" disabled={working} onclick={() => confirm(false)}>Keep files</button>
        <button class="btn danger" disabled={working} onclick={() => confirm(true)}
          >Delete files</button
        >
      </div>
    {:else if pending?.kind === "cancelAll"}
      <h2 class="dialog-title" id="delete-title">
        Stop {asked.length} download{asked.length === 1 ? "" : "s"}?
      </h2>
      <div class="dialog-body">
        <p>
          {pending.selection
            ? "The selected downloads that are running, waiting or paused stop"
            : "Everything that is running, waiting or paused stops"}, and what it has saved so far
          is deleted from the server. Finished downloads are not touched.
        </p>
      </div>
      <div class="dialog-actions">
        <button class="btn" disabled={working} onclick={() => dialog.close()}
          >Keep downloading</button
        >
        <button class="btn danger" disabled={working} onclick={() => confirm(true)}
          >{pending.selection ? "Stop and delete" : "Stop all and delete"}</button
        >
      </div>
    {:else if pending?.kind === "clearAll"}
      <h2 class="dialog-title" id="delete-title">
        Remove {asked.length} failed or stopped download{asked.length === 1 ? "" : "s"}?
      </h2>
      <div class="dialog-body">
        <p>
          They are removed from this list and the parts that were saved are deleted from the server.
        </p>
      </div>
      <div class="dialog-actions">
        <button class="btn" disabled={working} onclick={() => dialog.close()}>Cancel</button>
        <button class="btn danger" disabled={working} onclick={() => confirm(true)}>Remove</button>
      </div>
    {:else if pending?.kind === "cancel"}
      <h2 class="dialog-title" id="delete-title">Stop {downloadLabel(pending.d)}?</h2>
      <div class="dialog-body">
        <p>The download stops and what it has saved so far is deleted from the server.</p>
      </div>
      <div class="dialog-actions">
        <button class="btn" disabled={working} onclick={() => dialog.close()}
          >Keep downloading</button
        >
        <button class="btn danger" disabled={working} onclick={() => confirm(true)}
          >Stop and delete</button
        >
      </div>
    {:else if pending?.kind === "remove"}
      <h2 class="dialog-title" id="delete-title">Remove {downloadLabel(pending.d)}?</h2>
      <div class="dialog-body">
        <p>It is removed from this list and the part that was saved is deleted from the server.</p>
      </div>
      <div class="dialog-actions">
        <button class="btn" disabled={working} onclick={() => dialog.close()}>Cancel</button>
        <button class="btn danger" disabled={working} onclick={() => confirm(true)}>Remove</button>
      </div>
    {:else}
      <h2 class="dialog-title" id="delete-title">
        Delete {pending && "d" in pending ? downloadLabel(pending.d) : "download"}?
      </h2>
      <div class="dialog-body">
        <p>
          {pending && "d" in pending && pending.d.missing
            ? "The video is no longer on the server. Delete what is left of it, such as subtitles, or only remove it from this list."
            : "Delete the video and its subtitles from the server, or only remove it from this list and keep the files."}
        </p>
      </div>
      <div class="dialog-actions">
        <button class="btn" disabled={working} onclick={() => dialog.close()}>Cancel</button>
        <button class="btn" disabled={working} onclick={() => confirm(false)}>Keep files</button>
        <button class="btn danger" disabled={working} onclick={() => confirm(true)}
          >Delete files</button
        >
      </div>
    {/if}
    {#if failure}<p
        class="failure"
        role="alert"
        {@attach (el) => el.scrollIntoView({ block: "nearest" })}
      >
        {failure}
      </p>{/if}
  </div>
</dialog>

<style>
  .notice {
    display: flex;
    align-items: center;
    gap: 10px;
    padding: 12px 14px;
    border-radius: var(--radius-control);
    background: var(--surface-2);
    color: var(--muted);
    font-size: var(--fs-body);
  }
  .notice .btn {
    margin-left: auto;
    flex-shrink: 0;
  }
  .section-head {
    display: flex;
    flex-wrap: wrap;
    align-items: center;
    justify-content: space-between;
    gap: 8px 16px;
    /* As high as the buttons in it, which phones hide while selecting: the list must not move then. */
    min-height: 44px;
    margin: 24px 0 8px;
  }
  .page-heading + .section-head {
    margin-top: 0;
  }
  .section-head .section-title {
    margin: 0;
  }
  .tools {
    display: flex;
    align-items: center;
    gap: 2px;
    /* The label or the dots, not the room around them, end where the cards do. */
    margin: 0 -12px 0 auto;
  }
  .tools:has(.on) {
    margin-right: 0;
  }
  .select-toggle {
    display: inline-flex;
    align-items: center;
    gap: 8px;
    min-height: 44px;
    padding: 0 12px;
    border-radius: var(--radius-control);
    color: var(--muted);
    font-size: var(--fs-body);
    font-weight: 600;
    white-space: nowrap;
  }
  .select-toggle:hover {
    background: var(--surface-2);
    color: var(--text);
  }
  .select-toggle.on {
    background: var(--accent-soft);
    color: var(--accent);
  }
  /* Titles and buttons stay close enough to be read as one row. */
  .downloads {
    --lead: 48px;
    max-width: calc(880px + 2 * var(--gutter));
  }
  ul {
    list-style: none;
    margin: 0;
    padding: 0;
  }
  .rows-card {
    /* Where the text of a row starts. */
    --inset: calc(14px + var(--lead) + 14px);
  }
  .saved {
    display: grid;
    gap: 12px;
  }
  .row {
    position: relative;
    display: flex;
    align-items: center;
    gap: 14px;
    padding: 12px 8px 12px 14px;
  }
  .status.failure {
    color: var(--danger);
  }
  .status.gone {
    color: var(--warning);
  }
  /* The first column: artwork, what plays or what picks. */
  .lead {
    position: relative;
    display: grid;
    flex: none;
    place-items: center;
    width: var(--lead);
    border-radius: var(--radius-sm);
  }
  .lead > :global(*) {
    grid-area: 1 / 1;
  }
  .art {
    display: grid;
    place-items: center;
    width: 100%;
    aspect-ratio: 2 / 3;
    object-fit: cover;
    border-radius: var(--radius-sm);
    background: var(--surface-2);
    color: var(--faint);
  }
  .play {
    display: grid;
    place-items: center;
    width: 36px;
    height: 36px;
    border-radius: 50%;
    background: var(--surface-3);
    color: var(--text);
    transition:
      background-color 150ms,
      color 150ms;
  }
  .art + .play {
    z-index: 1;
    width: 32px;
    height: 32px;
    background: rgb(0 0 0 / 0.6);
    color: var(--on-image);
  }
  .art[aria-hidden]:has(+ .play) > :global(svg),
  .art[aria-hidden]:has(+ .pick) > :global(svg) {
    display: none;
  }
  button:hover:not(:disabled) .play {
    background: var(--accent);
    color: var(--accent-ink);
  }
  button:disabled .play {
    opacity: 0.5;
  }
  .text {
    flex: 1;
    min-width: 0;
    display: grid;
    gap: 3px;
  }
  .names {
    display: grid;
    gap: 3px;
    min-width: 0;
  }
  .title,
  .label {
    display: -webkit-box;
    overflow: hidden;
    -webkit-box-orient: vertical;
    -webkit-line-clamp: 2;
    line-clamp: 2;
    line-height: 1.35;
    overflow-wrap: anywhere;
  }
  .title {
    font-size: var(--fs-body-app);
    font-weight: 600;
  }
  a:hover .title {
    text-decoration: underline;
    text-underline-offset: 3px;
  }
  .label {
    display: block;
    font-size: var(--fs-body);
    text-overflow: ellipsis;
    white-space: nowrap;
  }
  .label.strong {
    font-weight: 500;
  }
  .status {
    font-size: var(--fs-body-sm);
    color: var(--muted);
    overflow-wrap: anywhere;
    font-variant-numeric: tabular-nums;
  }
  .status.clip {
    overflow: hidden;
    text-overflow: ellipsis;
    white-space: nowrap;
  }
  .row.split {
    flex-wrap: wrap;
    row-gap: 8px;
  }
  .below {
    display: grid;
    grid-template-columns: minmax(0, 1fr);
    gap: 3px;
    flex-basis: 100%;
    /* The row has less room on the right, for its buttons. */
    padding-right: 6px;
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
    border-radius: var(--radius-control);
    color: var(--muted);
  }
  .icon:hover {
    background: var(--surface-2);
    color: var(--text);
  }
  .icon:disabled {
    opacity: 0.5;
    cursor: default;
  }
  .group-head,
  .episode-main {
    display: flex;
    flex: 1;
    align-items: center;
    gap: 14px;
    min-width: 0;
    border-radius: var(--radius-sm);
    text-align: left;
  }
  .arrow {
    display: grid;
    flex: none;
    place-items: center;
    color: var(--muted);
  }
  .icon.arrow {
    /* Above what picks the row. */
    z-index: 2;
  }
  .group-head:hover .arrow {
    color: var(--text);
  }
  /* As high as the poster beside it, so that all of the row but the poster opens the episodes. */
  .group-head {
    align-self: stretch;
  }
  .poster .art {
    transition: opacity 150ms;
  }
  .poster:hover .art {
    opacity: 0.75;
  }
  .arrow > :global(svg) {
    transition: transform 200ms ease;
  }
  [aria-expanded="true"] .arrow > :global(svg),
  .arrow[aria-expanded="true"] > :global(svg) {
    transform: rotate(180deg);
  }
  @media (prefers-reduced-motion: reduce) {
    .arrow > :global(svg) {
      transition: none;
    }
  }
  .episode {
    padding-block: 4px;
  }
  .episode-main,
  .episode > .text {
    padding-block: 8px;
  }
  .episode-main:disabled {
    cursor: default;
  }
  /* Between a title and its episodes the list draws no line of its own: every episode does. */
  .episodes::before {
    display: none;
  }
  .episode::before {
    content: "";
    position: absolute;
    top: 0;
    right: 0;
    left: var(--inset);
    height: 1px;
    background: var(--hairline);
    pointer-events: none;
  }
  .row.picked {
    background: var(--selected);
  }
  .pick {
    z-index: 1;
    display: grid;
    place-items: center;
    cursor: pointer;
  }
  /* All of the row picks it, a link in it included. */
  .pick::after {
    content: "";
    position: absolute;
    inset: 0;
  }
  .row:has(.pick) .lead {
    position: static;
  }
  .pick input {
    appearance: none;
    display: grid;
    place-items: center;
    width: 26px;
    height: 26px;
    margin: 0;
    padding: 0;
    border: 2px solid var(--on-image);
    border-radius: 50%;
    background: rgb(0 0 0 / 0.55);
    cursor: pointer;
  }
  .pick input:is(:checked, :indeterminate) {
    border-color: var(--accent);
    background: var(--accent);
  }
  .pick input::before {
    content: "";
    width: 16px;
    height: 16px;
  }
  .pick input:checked::before {
    background: var(--accent-ink);
    mask: url("data:image/svg+xml,%3Csvg xmlns='http://www.w3.org/2000/svg' viewBox='0 0 24 24' fill='none' stroke='%23000' stroke-width='3' stroke-linecap='round' stroke-linejoin='round'%3E%3Cpath d='M20 6 9 17l-5-5'/%3E%3C/svg%3E")
      center / contain no-repeat;
  }
  .pick input:indeterminate::before {
    height: 2.5px;
    width: 12px;
    border-radius: 2px;
    background: var(--accent-ink);
    mask: none;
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
    border-radius: var(--radius-card);
    background: var(--surface-2);
    box-shadow: 0 8px 24px rgb(0 0 0 / 0.45);
  }
  .select-bar.with-bar {
    bottom: calc(var(--nav-h) + var(--bar-h) + var(--safe-b) + 16px);
  }
  .select-bar .count {
    margin-right: auto;
    font-size: var(--fs-body);
    font-weight: 600;
    font-variant-numeric: tabular-nums;
  }
  .bar-head,
  .bar-actions {
    display: flex;
    flex-wrap: wrap;
    align-items: center;
    gap: 8px;
  }
  .bar-actions {
    margin-left: auto;
  }
  .select-bar .btn {
    border-color: transparent;
    background: var(--surface-3);
  }
  .select-bar .btn:hover:not(:disabled) {
    background: color-mix(in srgb, var(--surface-3) 90%, white);
  }
  @media (min-width: 900px) {
    .select-bar {
      bottom: 16px;
    }
    .select-bar.with-bar {
      bottom: calc(var(--bar-h) + 24px);
    }
  }
  .loading {
    margin-top: 24px;
  }
  .line {
    width: min(60%, 260px);
    height: 14px;
    border-radius: var(--radius-xs);
  }
  .line.short {
    width: min(40%, 160px);
    height: 12px;
    margin-top: 6px;
  }
  .downloads-empty {
    max-width: 460px;
    margin: 24px auto 0;
  }
  .downloads-empty h2 {
    margin-top: 16px;
    color: var(--text);
    font-size: var(--fs-title-lg);
  }
  .downloads-empty p {
    margin: 10px 0 20px;
    font-size: var(--fs-body);
  }
  .delete-dialog .failure {
    margin: 16px 0 0;
    color: var(--danger);
    font-size: var(--fs-body);
    overflow-wrap: anywhere;
  }
  @media (max-width: 599px) {
    .page-heading {
      margin-bottom: 16px;
    }
    /* The bar below has "Done". */
    .select-toggle.on {
      display: none;
    }
    .select-bar {
      display: grid;
      gap: 8px;
      padding: 8px;
    }
    .bar-head .count {
      padding-left: 4px;
    }
    /* Count, "Select none" and Done stay on one row down to 320px. */
    .bar-head .btn {
      padding-inline: 10px;
    }
    .bar-actions {
      display: grid;
      grid-auto-flow: column;
      grid-auto-columns: minmax(0, 1fr);
      gap: 4px;
      margin: 0;
    }
    .bar-actions .btn {
      flex-direction: column;
      gap: 2px;
      min-height: 52px;
      padding: 4px 0;
      font-size: var(--fs-sm);
    }
  }
  /* The heading, "Select" and "…" stay on one line at 320px. */
  @media (max-width: 359px) {
    .section-head {
      gap: 8px;
    }
    .section-head .section-title {
      font-size: var(--fs-title);
    }
    .select-toggle :global(svg) {
      display: none;
    }
    .below .status {
      font-size: var(--fs-sm);
    }
    .downloads {
      --lead: 40px;
    }
  }
</style>
