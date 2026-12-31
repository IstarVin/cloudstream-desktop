<script lang="ts">
  import { api } from "#lib/api";
  import ConfirmDialog from "#lib/components/ConfirmDialog.svelte";
  import { watchedAgo } from "#lib/history-format";
  import { useSettings } from "#lib/settings/store.svelte";
  import { syncCounts } from "#lib/settings/summary";
  import { toasts } from "#lib/toast.svelte";
  import type { SyncBackup, SyncStatus } from "#lib/types";
  import { ChevronDown } from "@lucide/svelte";
  import { createQuery, useQueryClient } from "@tanstack/svelte-query";
  import Group from "../ui/Group.svelte";
  import Notice from "../ui/Notice.svelte";
  import Row from "../ui/Row.svelte";
  import SettingsPage from "../ui/SettingsPage.svelte";
  import SwitchRow from "../ui/SwitchRow.svelte";

  // Sharing with other servers through a hub (docs/SYNC.md): connecting, choosing how to join, and what to do afterwards.
  const store = useSettings();
  const client = useQueryClient();
  const sync = createQuery(() => ({
    queryKey: ["sync"],
    queryFn: api.sync,
    refetchInterval: 5000,
  }));
  const source = createQuery(() => ({ queryKey: ["plugin-source"], queryFn: api.pluginSource }));
  const s = $derived(sync.data);
  const host = $derived(s?.url ? new URL(s.url).host : "");
  const localEmpty = $derived(!!s && !Object.values(s.local).some(Boolean));
  const hubEmpty = $derived(!!s?.hub && !Object.values(s.hub).some(Boolean));

  const formatWhen = (time: number) =>
    new Date(time).toLocaleString(undefined, { dateStyle: "medium", timeStyle: "short" });

  let url = $state("");
  let key = $state("");
  let connecting = $state(false);
  let connectError = $state("");

  type Question =
    | { action: "hub" | "merge" | "replace" | "disconnect" }
    | { action: "restore"; backup: SyncBackup };
  let asking = $state<Question | null>(null);
  /** With "Merge": this server's source profiles instead of the hub's. They are numbered, so both lists can't be put together. */
  let keepProfiles = $state(false);
  const bothProfiles = $derived(!!s?.hub?.profiles && !!s.local.profiles);
  let busy = $state(false);
  let backupsOpen = $state(false);
  let checking = $state(false);

  /** Shows what the server answered. What it has may be other data now, so everything else is asked for again. */
  function show(status: SyncStatus) {
    client.setQueryData(["sync"], status);
    void client.invalidateQueries({ predicate: (query) => query.queryKey[0] !== "sync" });
  }

  async function connect(event: SubmitEvent) {
    event.preventDefault();
    if (connecting) return;
    connecting = true;
    connectError = "";
    try {
      const status = await api.syncConnect(url, key);
      show(status);
      url = key = "";
      if (status.state === "joined") toasts.show("Connected. The hub has this server's data now.");
    } catch (e) {
      connectError = e instanceof Error ? e.message : "Couldn't connect. Try again.";
      // It may be connected and only have failed after that.
      void sync.refetch();
    } finally {
      connecting = false;
    }
  }

  const DONE = {
    hub: "This server has the hub's data now",
    merge: "Merged with the hub",
    replace: "The hub has this server's data now",
    disconnect: "Disconnected. Everything stays on this server",
    restore: "Backup restored",
  };
  const run = (q: Question) => {
    switch (q.action) {
      case "hub":
      case "merge":
        return api.syncJoin(q.action, q.action === "merge" && bothProfiles && keepProfiles);
      case "replace":
        return api.syncReplaceHub();
      case "disconnect":
        return api.syncDisconnect();
      case "restore":
        return api.syncRestore(q.backup.id);
    }
  };
  async function answer() {
    if (!asking) return;
    busy = true;
    try {
      show(await run(asking));
      toasts.show(DONE[asking.action]);
    } catch (e) {
      toasts.error(e);
      void sync.refetch();
    } finally {
      busy = false;
      asking = null;
    }
  }

  async function syncNow() {
    checking = true;
    try {
      show(await api.syncNow());
    } catch (e) {
      toasts.error(e);
    } finally {
      checking = false;
    }
  }

  const REASONS: Record<SyncBackup["reason"], string> = {
    join: "Before using the hub's data",
    merge: "Before merging with the hub",
    replaced: "Before another server replaced the hub's data",
    restore: "Before restoring a backup",
  };
  const TITLES = {
    hub: "Use the hub's data?",
    merge: "Merge with the hub?",
    replace: "Replace the hub's data?",
    disconnect: "Disconnect from the hub?",
    restore: "Restore this backup?",
  };
  const CONFIRMS = {
    hub: "Use hub's data",
    merge: "Merge",
    replace: "Replace",
    disconnect: "Disconnect",
    restore: "Restore",
  };
</script>

<SettingsPage id="sync">
  {#if sync.isPending}
    <Group><Row label="Loading…" /></Group>
  {:else if sync.isError || !s}
    <Group>
      <Row label="Couldn't load the sync status">
        <button class="btn" onclick={store.retry}>Try again</button>
      </Row>
    </Group>
  {:else if s.state === "off"}
    <Group
      label="Connect to a hub"
      note="Connect the server whose data you want everywhere first: it fills an empty hub. The others can then take that data."
    >
      <form onsubmit={connect}>
        <p>
          Servers on the same hub share their history, watched episodes, library, plugin repos,
          which plugins are on and their settings, source profiles and playback settings. The hub is
          a Cloudflare Worker you deploy yourself.
        </p>
        <label
          >Hub address<input
            type="url"
            bind:value={url}
            required
            autocomplete="off"
            spellcheck="false"
            placeholder="https://cloudstream-hub.example.workers.dev"
            readonly={connecting}
          /></label
        >
        <label
          >API key<input
            type="password"
            bind:value={key}
            required
            autocomplete="off"
            spellcheck="false"
            readonly={connecting}
            aria-describedby="sync-key-help"
          /><small id="sync-key-help">Make one for this server on the hub's Servers page.</small
          ></label
        >
        {#if connectError}<p class="error" role="alert">{connectError}</p>{/if}
        <div class="actions">
          <button class="btn primary" disabled={connecting}
            >{connecting ? "Connecting…" : "Connect"}</button
          >
        </div>
      </form>
    </Group>
  {:else}
    {#if s.error}
      <Notice tone="danger">
        <p>{s.error}</p>
        <p>
          Everything keeps working here{s.pending > 0 ? ", and changes are sent later" : ""}.
        </p>
      </Notice>
    {:else if s.paused === "emptied"}
      <Notice>
        <p>The hub has no data any more, so sync is paused. Nothing was deleted here.</p>
      </Notice>
    {/if}

    <Group>
      <Row
        label={host}
        help={s.state === "joined"
          ? `${s.lastSync ? `Last synced ${watchedAgo(s.lastSync).toLowerCase()}` : "Not synced since the server started"}${s.pending > 0 ? `. ${s.pending} ${s.pending === 1 ? "change" : "changes"} to send` : ""}`
          : s.hub
            ? `Has ${syncCounts(s.hub)}`
            : "Looking at what the hub has…"}
      >
        <button class="btn" onclick={syncNow} disabled={checking}
          >{checking ? "Checking…" : s.state === "joined" ? "Sync now" : "Check again"}</button
        >
      </Row>
    </Group>

    {#if source.data?.mode === "dev"}
      <Notice>
        <p>
          This server uses local plugins (developer mode), so its plugins and repos aren't shared.
          Everything else is.
        </p>
      </Notice>
    {/if}

    {#if s.state === "choose" && s.hub}
      <Group
        label="How should this server join?"
        note="{localEmpty
          ? 'This server has nothing to share yet.'
          : `This server has ${syncCounts(s.local)}. It is saved to a backup first.`} After joining, a change on any server reaches all of them."
      >
        {#if !hubEmpty}
          <Row label="Use the hub's data" help="Replaces what is shared on this server.">
            <button class="btn primary" onclick={() => (asking = { action: "hub" })}>Use</button>
          </Row>
          <Row label="Merge" help="Keeps both. Where both have the same episode, the newest stays.">
            <button class="btn" onclick={() => (asking = { action: "merge" })}>Merge</button>
          </Row>
        {/if}
        <Row
          label="Use this server's data"
          help={hubEmpty
            ? "Fills the hub with it."
            : "Replaces what is on the hub, and with it on every other server."}
        >
          <button
            class={["btn", hubEmpty ? "primary" : "danger"]}
            onclick={() => (asking = { action: "replace" })}>{hubEmpty ? "Fill" : "Replace"}</button
          >
        </Row>
      </Group>
    {/if}

    {#if s.state === "joined" || !s.fixed}
      <Group
        note={s.fixed
          ? "The hub is set by CLOUDSTREAM_SYNC_URL on the server, so it can only be left there."
          : undefined}
      >
        {#if s.state === "joined"}
          <Row
            label="Replace the hub's data"
            help="Puts this server's data on the hub and on every other server, to start over from here."
          >
            <button class="btn danger" onclick={() => (asking = { action: "replace" })}
              >Replace</button
            >
          </Row>
        {/if}
        {#if !s.fixed}
          <Row label="Disconnect" help="Everything stays on this server and stops being shared.">
            <button class="btn" onclick={() => (asking = { action: "disconnect" })}
              >Disconnect</button
            >
          </Row>
        {/if}
      </Group>
    {/if}
  {/if}

  {#if store.settings.data?.sync_plugin_settings !== undefined}
    <Group>
      <SwitchRow
        label="Share plugin settings"
        help="What you enter in a plugin's settings, which can include logins. The hub keeps them unencrypted in your Cloudflare account."
        checked={store.settings.data.sync_plugin_settings}
        onchange={(on) => store.save({ sync_plugin_settings: on })}
      />
    </Group>
  {/if}

  {#if s?.backups.length}
    <Group
      note="What was shared on this server before something took its place. The last five are kept."
    >
      <Row
        as="button"
        type="button"
        active
        label="Backups"
        help="{s.backups.length} saved · latest {formatWhen(s.backups[0].at)}"
        aria-expanded={backupsOpen}
        onclick={() => (backupsOpen = !backupsOpen)}
      >
        <span class={["fold", { open: backupsOpen }]}
          ><ChevronDown size={20} strokeWidth={1.8} aria-hidden="true" /></span
        >
      </Row>
      {#if backupsOpen}
        {#each s.backups as backup (backup.id)}
          <Row
            label={REASONS[backup.reason]}
            help="{formatWhen(backup.at)} · {syncCounts(backup.counts)}"
          >
            <button
              class="btn"
              aria-label="Restore the backup from {formatWhen(backup.at)}"
              onclick={() => (asking = { action: "restore", backup })}>Restore</button
            >
          </Row>
        {/each}
      {/if}
    </Group>
  {/if}
</SettingsPage>

{#if asking && s}
  <ConfirmDialog
    title={asking.action === "replace" && hubEmpty && s.state === "choose"
      ? "Fill the hub?"
      : TITLES[asking.action]}
    confirm={asking.action === "replace" && hubEmpty && s.state === "choose"
      ? "Fill"
      : CONFIRMS[asking.action]}
    busyLabel="Working…"
    danger={asking.action === "hub" || (asking.action === "replace" && !hubEmpty)}
    {busy}
    onconfirm={answer}
    oncancel={() => (asking = null)}
  >
    {#if asking.action === "hub"}
      <p>
        What this server has ({syncCounts(s.local)}) is replaced with what the hub has ({syncCounts(
          s.hub ?? {},
        )}).
      </p>
      <p>Downloads and sign-ins stay{localEmpty ? "." : ", and a backup is saved first."}</p>
    {:else if asking.action === "merge"}
      <p>
        Every connected server gets what this one has ({syncCounts(s.local)}), and this one gets
        what the hub has ({syncCounts(s.hub ?? {})}).
      </p>
      {#if bothProfiles}
        <label class="choice">
          <input type="checkbox" role="switch" bind:checked={keepProfiles} disabled={busy} />
          <span
            >Keep this server's source profiles<small
              >Otherwise the hub's take their place. Only one list can stay.</small
            ></span
          >
        </label>
      {/if}
      {#if !localEmpty}<p>A backup of this server is saved first.</p>{/if}
    {:else if asking.action === "replace"}
      <p>
        The hub gets what this server has ({syncCounts(s.local)}){hubEmpty && s.state === "choose"
          ? "."
          : ", and what other servers added is gone from it."}
      </p>
      {#if !(hubEmpty && s.state === "choose")}
        <p>Every other server takes this data too. Each one saves a backup of its own first.</p>
      {/if}
    {:else if asking.action === "disconnect"}
      <p>
        Nothing is deleted, here or on the hub. To take this server's access away too, remove it on
        the hub's Servers page.
      </p>
    {:else if asking.action === "restore"}
      <p>
        What is shared on this server is replaced with the backup from {formatWhen(
          asking.backup.at,
        )}: {syncCounts(asking.backup.counts)}.
      </p>
      <p>
        {s.state === "off"
          ? "What is here now is saved to a backup first."
          : "Sync stops on this server, or the hub's data would replace it again. What is here now is saved to a backup first."}
      </p>
    {/if}
  </ConfirmDialog>
{/if}

<style>
  form {
    display: grid;
    gap: 16px;
    padding: 16px;
  }
  form p {
    max-width: 62ch;
    margin: 0;
    color: var(--muted);
    font-size: var(--fs-body);
  }
  label {
    display: grid;
    gap: 6px;
    max-width: 420px;
    font-size: var(--fs-body);
    font-weight: 500;
  }
  small {
    color: var(--muted);
    font-size: var(--fs-body-sm);
    font-weight: 400;
  }
  form .error {
    color: var(--danger);
    font-size: var(--fs-body-sm);
  }
  .choice {
    display: flex;
    align-items: center;
    gap: 12px;
    max-width: none;
    margin-block: 12px;
    color: var(--text);
  }
  .choice span {
    display: grid;
    gap: 2px;
  }
  .actions {
    display: flex;
  }
  .fold {
    display: flex;
    color: var(--muted);
    transition: transform 150ms ease;
  }
  .fold.open {
    transform: rotate(180deg);
  }
  @media (prefers-reduced-motion: reduce) {
    .fold {
      transition: none;
    }
  }
</style>
