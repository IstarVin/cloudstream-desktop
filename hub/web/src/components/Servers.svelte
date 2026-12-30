<script lang="ts">
  import { Check, Copy, Server, Share2 } from "@lucide/svelte";
  import { tick } from "svelte";
  import { api, isSignedOut, messageOf } from "../api";
  import ConfirmDialog from "./ConfirmDialog.svelte";

  // The servers that may use this account, each with an API key of its own.
  let { onexpired }: { onexpired: () => void } = $props();

  interface Key {
    id: string;
    name: string;
    createdAt: number;
    /** 0 until the key is used. */
    lastUsedAt: number;
    /** What the server that used it last calls itself. */
    serverName: string;
  }

  let keys = $state<Key[] | null>(null);
  let sharedSecret = $state(false);
  let loadError = $state("");

  let adding = $state(false);
  let name = $state("");
  let formError = $state("");
  let busy = $state(false);
  /** The key just made. It can't be shown again once this is gone. */
  let made = $state<{ name: string; secret: string } | null>(null);
  let copied = $state(false);
  let copyError = $state("");

  let removing = $state<Key | null>(null);
  let message = $state("");
  let failed = $state(false);

  let addButton = $state<HTMLButtonElement>();
  let keyField = $state<HTMLInputElement>();

  async function load() {
    loadError = "";
    try {
      const found = await api<{ keys: Key[]; sharedSecret: boolean }>("keys");
      keys = found.keys;
      sharedSecret = found.sharedSecret;
    } catch (e) {
      if (isSignedOut(e)) return onexpired();
      loadError = messageOf(e);
    }
  }
  void load();

  function add() {
    message = formError = name = "";
    adding = true;
  }
  async function closeForm() {
    adding = false;
    made = null;
    copied = false;
    copyError = "";
    await tick();
    addButton?.focus();
  }
  async function create(event: SubmitEvent) {
    event.preventDefault();
    if (busy) return;
    formError = "";
    busy = true;
    try {
      const { key, secret } = await api<{ key: Key; secret: string }>("keys/create", { name });
      keys = [...(keys ?? []), key];
      made = { name: key.name, secret };
      adding = false;
      await tick();
      keyField?.focus();
      keyField?.select();
    } catch (e) {
      if (isSignedOut(e)) return onexpired();
      formError = messageOf(e);
    } finally {
      busy = false;
    }
  }
  async function copy() {
    if (!made) return;
    try {
      await navigator.clipboard.writeText(made.secret);
      copied = true;
      copyError = "";
    } catch {
      keyField?.focus();
      keyField?.select();
      copyError = "Could not copy the key. It is selected, so you can copy it yourself.";
    }
  }
  async function remove() {
    if (!removing) return;
    const { id, name: removed } = removing;
    message = "";
    busy = true;
    try {
      await api("keys/revoke", { id });
      keys = (keys ?? []).filter((k) => k.id !== id);
      failed = false;
      message = `Removed ${removed}.`;
    } catch (e) {
      if (isSignedOut(e)) return onexpired();
      failed = true;
      message = messageOf(e);
    } finally {
      busy = false;
      removing = null;
    }
  }

  const relative = new Intl.RelativeTimeFormat("en", { numeric: "auto" });
  function ago(time: number): string {
    const minutes = Math.round((Date.now() - time) / 60_000);
    // Use is noted every ten minutes at most, so anything finer would be made up.
    if (minutes < 15) return "just now";
    if (minutes < 60) return relative.format(-minutes, "minute");
    if (minutes < 24 * 60) return relative.format(-Math.round(minutes / 60), "hour");
    return relative.format(-Math.round(minutes / 1440), "day");
  }
  function usage(key: Key): string {
    if (!key.lastUsedAt) return "Not used yet";
    const by = key.serverName && key.serverName !== key.name ? ` by ${key.serverName}` : "";
    return `Used ${ago(key.lastUsedAt)}${by}`;
  }
</script>

{#if loadError}
  <div class="card">
    <p class="error" role="alert">{loadError}</p>
    <button class="btn" onclick={load}>Try again</button>
  </div>
{:else if keys === null}
  <div class="card" role="status">
    <span class="sr-only">Loading…</span>
    <span class="bone"></span>
  </div>
{:else}
  {#if made}
    <section class="card made" aria-labelledby="made-heading">
      <h2 id="made-heading">API key for {made.name}</h2>
      <p class="help">Copy it now. It won't be shown again.</p>
      <input
        bind:this={keyField}
        value={made.secret}
        readonly
        spellcheck="false"
        aria-label="API key"
        onfocus={(e) => e.currentTarget.select()}
      />
      <p class="help">
        On the server, set <code>CLOUDSTREAM_AUTH_URL</code> to <code>{location.origin}</code> and
        <code>CLOUDSTREAM_AUTH_SECRET</code> to this key, then restart it.
      </p>
      {#if copyError}<p class="error" role="alert">{copyError}</p>{/if}
      <div class="dialog-actions">
        <button class="btn" onclick={closeForm}>Done</button>
        <button class="btn primary" onclick={copy}>
          {#if copied}<Check size={18} aria-hidden="true" />{:else}<Copy
              size={18}
              aria-hidden="true"
            />{/if}
          <span aria-live="polite">{copied ? "Copied" : "Copy key"}</span>
        </button>
      </div>
    </section>
  {/if}

  <div class="rows-card">
    {#each keys as key (key.id)}
      <div class="row">
        <span class="row-tile" aria-hidden="true"><Server size={20} strokeWidth={1.8} /></span>
        <span class="copy">
          <span class="name">{key.name}</span>
          <span class="help">{usage(key)}</span>
        </span>
        <button
          class="btn danger"
          aria-label="Remove {key.name}"
          onclick={() => {
            message = "";
            removing = key;
          }}
          disabled={busy}>Remove</button
        >
      </div>
    {:else}
      <p class="empty">No servers yet. Add one to get its API key.</p>
    {/each}
    {#if sharedSecret}
      <div class="row">
        <span class="row-tile" aria-hidden="true"><Share2 size={20} strokeWidth={1.8} /></span>
        <span class="copy">
          <span class="name">Shared secret</span>
          <span class="help"
            >Servers that use <code>SERVER_SECRET</code> can still sign devices in. Once each has its
            own key, delete the secret from the Worker.</span
          >
        </span>
      </div>
    {/if}
    {#if adding}
      <form onsubmit={create}>
        <label
          >Server name<input
            bind:value={name}
            required
            maxlength="100"
            autocomplete="off"
            placeholder="Home server"
            readonly={busy}
            {@attach (input) => input.focus()}
          /></label
        >
        {#if formError}<p class="error" role="alert">{formError}</p>{/if}
        <div class="dialog-actions">
          <button class="btn" type="button" onclick={closeForm} disabled={busy}>Cancel</button>
          <button class="btn primary" disabled={busy}>{busy ? "Creating…" : "Create key"}</button>
        </div>
      </form>
    {/if}
  </div>
  {#if !adding && !made}
    <button class="btn add" bind:this={addButton} onclick={add}>Add a server</button>
  {/if}
  <p class={["message", { failed }]} role="status">{message}</p>
{/if}

{#if removing}
  <ConfirmDialog
    title="Remove {removing.name}?"
    confirm="Remove"
    busyLabel="Removing…"
    {busy}
    onconfirm={remove}
    oncancel={() => (removing = null)}
  >
    <p>
      Its API key stops working at once, so no new device can sign in there. Devices already signed
      in on that server can go on for up to a day.
    </p>
  </ConfirmDialog>
{/if}

<style>
  .bone {
    display: block;
    height: 56px;
    border-radius: var(--radius);
  }
  .row {
    /* The hairline above starts past the tile, where the text does. */
    --inset: 66px;
    display: flex;
    align-items: center;
    gap: 14px;
    min-height: 56px;
    padding: 14px 16px;
  }
  .copy {
    display: grid;
    flex: 1;
    gap: 2px;
    min-width: 0;
    line-height: 20px;
    overflow-wrap: anywhere;
  }
  .name {
    font-weight: 500;
  }
  .help,
  .empty {
    color: var(--muted);
    font-size: var(--fs-body);
  }
  .empty {
    padding: 20px 16px;
  }
  code {
    color: var(--text);
    font-size: 0.93em;
    overflow-wrap: anywhere;
  }
  form {
    gap: 16px;
    padding: 16px;
  }
  .add {
    width: 100%;
    min-height: 48px;
    margin-top: 16px;
  }
  .made {
    margin-bottom: 16px;
  }
  .made h2 {
    font-size: var(--fs-title);
    font-weight: 600;
    line-height: 24px;
    overflow-wrap: anywhere;
  }
  .made input {
    margin: 16px 0;
    font-family: ui-monospace, monospace;
    font-size: var(--fs-body);
  }
  .made .dialog-actions {
    margin-top: 20px;
  }
  .made .error {
    margin-top: 12px;
  }
  .message {
    margin-top: 10px;
    padding-inline: 16px;
    color: var(--good);
    font-size: var(--fs-body-sm);
  }
  .failed {
    color: var(--danger);
  }
</style>
