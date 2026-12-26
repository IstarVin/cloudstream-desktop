<script lang="ts">
  import {
    CircleAlert,
    CircleCheck,
    ExternalLink,
    Globe,
    LoaderCircle,
    LogOut,
    RefreshCw,
  } from "@lucide/svelte";
  import { onMount } from "svelte";
  import { browser } from "wxt/browser";
  import DeviceList from "../../components/DeviceList.svelte";
  import Logo from "../../components/Logo.svelte";
  import { send, type MatchResult, type State } from "../../lib/messages";
  import * as store from "../../lib/storage";
  import type { DeviceInfo } from "../../lib/types";

  let st = $state<State | null>(null);
  let error = $state<string | null>(null);
  let busy = $state<string | null>(null);
  let editingServer = $state(false);
  let serverInput = $state("");

  let tabUrl = $state<string | null>(null);
  let match = $state<MatchResult | null>(null);
  let devices = $state<DeviceInfo[] | null>(null);
  let devicesLoading = $state(false);
  let playing = $state<string | null>(null);
  let played = $state<{ ok: boolean; text: string } | null>(null);
  let now = $state(Date.now());

  const step = $derived(
    !st
      ? "loading"
      : !st.serverUrl || editingServer
        ? "server"
        : !st.hostAccess
          ? "access"
          : !st.signedIn
            ? "signin"
            : "ready",
  );
  const secondsLeft = $derived(
    st?.pending ? Math.max(0, Math.round((st.pending.expiresAt - now) / 1000)) : 0,
  );

  async function load() {
    st = await send("state", {});
    if (st.signedIn) {
      if (tabUrl) match = await send("match", { url: tabUrl });
      if (match?.provider) loadDevices();
    }
  }

  /** The first load, retried once: right after the browser starts, the background may not be listening yet. */
  async function firstLoad() {
    try {
      await load();
    } catch {
      await new Promise((r) => setTimeout(r, 500));
      await load().catch((e) => {
        st = null;
        error = `Couldn't reach the extension's background: ${e instanceof Error ? e.message : e}`;
      });
    }
  }

  async function setHidden(input: HTMLInputElement) {
    if (!tabUrl) return;
    const hidden = !input.checked;
    await run("hide", async () => {
      await send("hide", { url: tabUrl!, hidden });
      match = await send("match", { url: tabUrl! });
    });
    // Back to what is saved, if that failed.
    input.checked = !match?.hidden;
  }

  async function loadDevices() {
    devicesLoading = true;
    const r = await send("devices", {}).catch((e) => ({ ok: false as const, error: String(e) }));
    devicesLoading = false;
    if (r.ok) devices = r.devices;
    else error = r.error;
  }

  /** Runs an action with a busy marker; its error, if any, shows under the step. */
  async function run(name: string, action: () => Promise<{ ok: boolean; error?: string } | void>) {
    busy = name;
    error = null;
    try {
      const r = await action();
      if (r && !r.ok) error = r.error ?? "Something went wrong";
    } catch (e) {
      error = e instanceof Error ? e.message : String(e);
    } finally {
      busy = null;
    }
  }

  const connect = (e: SubmitEvent) => {
    e.preventDefault();
    return run("connect", async () => {
      const r = await send("connect", { url: serverInput });
      await load();
      if (r.ok) editingServer = false;
      return r;
    });
  };

  function grantAccess() {
    // Must be called straight from the click: browsers only show permission prompts for user gestures.
    browser.permissions
      .request({ origins: ["<all_urls>"] })
      .then(load)
      .catch((e) => (error = String(e)));
  }

  const signIn = () =>
    run("signin", async () => {
      const r = await send("signIn", {});
      await load();
      return r;
    });

  async function openApproval() {
    if (st?.pending) await browser.tabs.create({ url: st.pending.verificationUri });
  }

  async function copyCode() {
    if (st?.pending) await navigator.clipboard.writeText(st.pending.userCode).catch(() => {});
  }

  const cancelSignIn = () => run("cancel", async () => void (st = await send("cancelSignIn", {})));
  const signOut = () => run("signout", async () => void (st = await send("signOut", {})));
  const disconnect = () =>
    run("disconnect", async () => {
      st = await send("disconnect", {});
      editingServer = false;
      serverInput = "";
    });
  const refresh = () =>
    run("refresh", async () => {
      const r = await send("refresh", {});
      await load();
      return r;
    });

  async function openTitle() {
    if (!tabUrl) return;
    await run("open", async () => {
      const r = await send("open", { url: tabUrl! });
      if (r.ok) window.close();
      return r;
    });
  }

  async function playOn(d: DeviceInfo) {
    if (!tabUrl) return;
    playing = d.id;
    played = null;
    const r = await send("play", { url: tabUrl, device: d.id });
    playing = null;
    played = r.ok ? { ok: true, text: r.message } : { ok: false, text: r.error };
  }

  function editServer() {
    serverInput = st?.serverUrl ?? "";
    editingServer = true;
  }

  function ago(at: number | null) {
    if (!at) return "never";
    const min = Math.round((now - at) / 60000);
    return min < 1 ? "just now" : min < 60 ? `${min} min ago` : `${Math.round(min / 60)} h ago`;
  }

  onMount(() => {
    browser.tabs.query({ active: true, currentWindow: true }).then(([tab]) => {
      const url = tab?.url;
      tabUrl = url && /^https?:/.test(url) ? url : null;
      firstLoad();
    });
    // The background finishes the sign-in (the popup may have closed meanwhile); follow it here.
    const unwatch = [
      store.token.watch(load),
      store.pendingSignIn.watch(load),
      store.providers.watch(load),
    ];
    const timer = setInterval(() => (now = Date.now()), 1000);
    return () => {
      unwatch.forEach((u) => u());
      clearInterval(timer);
    };
  });
</script>

<header>
  <Logo size={28} />
  <div class="who">
    <strong>Cloudstream</strong>
    {#if st?.serverUrl && step !== "server"}
      <span title={st.serverUrl}>{st.serverName ?? new URL(st.serverUrl).host}</span>
    {/if}
  </div>
  {#if step === "ready"}
    <button
      class="icon"
      title="Open Cloudstream"
      aria-label="Open Cloudstream"
      onclick={() => browser.tabs.create({ url: st!.serverUrl! })}
    >
      <ExternalLink size={20} strokeWidth={1.8} aria-hidden="true" />
    </button>
  {/if}
</header>

<main>
  {#if step === "loading"}
    {#if !error}
      <p class="loading" role="status">
        <LoaderCircle class="spin" size={20} strokeWidth={1.8} aria-label="Loading" />
      </p>
    {/if}
  {:else if step === "server"}
    <form onsubmit={connect}>
      <h1>Connect to your server</h1>
      <p class="help">The address you open Cloudstream Desktop at.</p>
      <!-- svelte-ignore a11y_autofocus -->
      <input
        class="field"
        type="text"
        inputmode="url"
        autocomplete="url"
        spellcheck="false"
        placeholder="https://cloudstream.example.com"
        aria-label="Server address"
        bind:value={serverInput}
        autofocus
      />
      <div class="answers">
        {#if editingServer && st?.serverUrl}
          <button type="button" class="btn" onclick={() => (editingServer = false)}>Cancel</button>
        {/if}
        <button class="btn primary" disabled={busy !== null || !serverInput.trim()}
          >{busy === "connect" ? "Connecting…" : "Connect"}</button
        >
      </div>
    </form>
  {:else if step === "access"}
    <section>
      <h1>Allow access to sites</h1>
      <p class="help">
        To add Cloudstream actions to provider sites, the extension needs to read the pages you
        visit. It only talks to your server.
      </p>
      <button class="btn primary" onclick={grantAccess}>Allow access to all sites</button>
    </section>
  {:else if step === "signin"}
    <section>
      {#if st?.pending && !st.pending.error}
        <h1>Approve this browser</h1>
        <p class="help">Open the approval page, sign in, and confirm this code.</p>
        <button
          class="code"
          title="Copy code"
          aria-label="Copy code {st.pending.userCode.split('').join(' ')}"
          onclick={copyCode}
          >{st.pending.userCode.slice(0, 3)}
          {st.pending.userCode.slice(3)}</button
        >
        <p class="waiting">
          Waiting for approval · {Math.floor(secondsLeft / 60)}:{String(secondsLeft % 60).padStart(
            2,
            "0",
          )}
        </p>
        <div class="answers">
          <button class="btn" onclick={cancelSignIn}>Cancel</button>
          <button class="btn primary" onclick={openApproval}>Open approval page</button>
        </div>
      {:else}
        <h1>Sign in</h1>
        <p class="help">
          Approve this browser from a device that's already signed in to your server, as you would a
          TV.
        </p>
        {#if st?.pending?.error}
          <p class="message bad" role="alert">{st.pending.error}</p>
        {/if}
        <button class="btn primary" disabled={busy !== null} onclick={signIn}
          >{busy === "signin" ? "Getting a code…" : "Get a sign-in code"}</button
        >
      {/if}
    </section>
  {:else if step === "ready"}
    {#if match?.provider}
      <div class="card site">
        <div class="provider">
          <span class="row-tile">
            {#if match.provider.iconUrl}
              <img src={match.provider.iconUrl} alt="" width="36" height="36" />
            {:else}
              <Globe size={20} strokeWidth={1.8} aria-hidden="true" />
            {/if}
          </span>
          <div class="copy">
            <h1 class="name">{match.provider.name}</h1>
            <p class="help">{new URL(tabUrl!).host.replace(/^www\./, "")}</p>
          </div>
        </div>
        <button class="btn primary" disabled={busy !== null} onclick={openTitle}
          >{busy === "open" ? "Opening…" : "Open in Cloudstream"}</button
        >
      </div>

      <section class="group" aria-labelledby="play-on">
        <h2 id="play-on">Play on</h2>
        <div class="card">
          <DeviceList {devices} loading={devicesLoading} busy={playing} rows onpick={playOn} />
        </div>
        {#if played}
          <p class={["message", played.ok ? "ok" : "bad"]} role="status">
            {#if played.ok}<CircleCheck size={16} strokeWidth={1.8} aria-hidden="true" />
            {:else}<CircleAlert size={16} strokeWidth={1.8} aria-hidden="true" />{/if}
            <span>{played.text}</span>
          </p>
        {/if}
      </section>

      <label class="card setting">
        <span class="copy">
          <span class="name">Page button</span>
          <span class="help">Shown in the corner of this site.</span>
        </span>
        <input
          type="checkbox"
          role="switch"
          checked={!match.hidden}
          onchange={(e) => setHidden(e.currentTarget)}
        />
      </label>
    {:else}
      <div class="card none">
        <h1 class="name">
          {tabUrl
            ? "This site isn't one of your providers"
            : "Open a provider's site to use Cloudstream on it"}
        </h1>
        <p class="help">Right-click a title link on a provider site to open or play it.</p>
      </div>
    {/if}
  {/if}

  {#if error}
    <p class="message bad" role="alert">
      <CircleAlert size={16} strokeWidth={1.8} aria-hidden="true" /> <span>{error}</span>
    </p>
  {/if}
</main>

{#if st?.serverUrl && step !== "server" && step !== "loading"}
  <footer>
    {#if step === "ready"}
      <span class="count"
        >{st.providerCount}
        {st.providerCount === 1 ? "site" : "sites"} · {ago(st.providersFetchedAt)}</span
      >
      <button
        class="icon"
        title="Refresh providers"
        aria-label="Refresh providers"
        disabled={busy !== null}
        onclick={refresh}
      >
        <RefreshCw
          class={busy === "refresh" ? "spin" : ""}
          size={18}
          strokeWidth={1.8}
          aria-hidden="true"
        />
      </button>
    {/if}
    <span class="space"></span>
    <button class="quiet" onclick={editServer}>Change server</button>
    {#if st.signedIn}
      <button class="icon" title="Sign out" aria-label="Sign out" onclick={signOut}>
        <LogOut size={18} strokeWidth={1.8} aria-hidden="true" />
      </button>
    {:else}
      <button class="quiet" onclick={disconnect}>Forget server</button>
    {/if}
  </footer>
{/if}

<style>
  header {
    display: flex;
    flex: none;
    align-items: center;
    gap: 12px;
    min-height: 44px;
    margin: 12px 8px 0 16px;
  }
  .who {
    display: grid;
    flex: 1;
    min-width: 0;
    line-height: 20px;
  }
  .who strong {
    font-weight: 600;
  }
  .who span {
    overflow: hidden;
    color: var(--muted);
    font-size: var(--fs-body-sm);
    line-height: 18px;
    text-overflow: ellipsis;
    white-space: nowrap;
  }
  main {
    display: grid;
    grid-template-columns: minmax(0, 1fr);
    gap: 16px;
    min-height: 0;
    padding: 8px 16px 12px;
    overflow-y: auto;
    scrollbar-width: thin;
    scrollbar-color: var(--surface-3) transparent;
  }
  .loading {
    display: grid;
    place-items: center;
    min-height: 120px;
    color: var(--muted);
  }
  h1,
  h2,
  p {
    margin: 0;
  }
  h1 {
    font-size: var(--fs-title-lg);
    font-weight: 700;
    letter-spacing: -0.01em;
    line-height: 1.2;
    overflow-wrap: anywhere;
    text-wrap: balance;
  }
  .help {
    color: var(--muted);
    font-size: var(--fs-body);
    font-weight: 400;
    line-height: 20px;
    overflow-wrap: anywhere;
  }
  /* The steps of setting up: a heading, what it is about, and the way on. */
  form,
  main > section:not(.group) {
    display: grid;
    gap: 16px;
  }
  h1 + .help {
    margin-top: -8px;
  }
  .answers {
    display: flex;
    flex-wrap: wrap;
    gap: 10px;
  }
  .answers .btn {
    flex: 1 1 auto;
  }
  .btn {
    min-height: 48px;
  }
  .code {
    padding: 16px 12px;
    border-radius: var(--radius);
    background: var(--surface-2);
    font-size: 32px;
    font-weight: 700;
    letter-spacing: 0.08em;
    line-height: 1.2;
    font-variant-numeric: tabular-nums;
    text-align: center;
    cursor: copy;
    transition: background-color 150ms;
  }
  .code:hover {
    background: var(--surface-3);
  }
  .waiting {
    margin-top: -4px;
    color: var(--muted);
    font-size: var(--fs-body-sm);
    font-variant-numeric: tabular-nums;
    text-align: center;
  }
  .site {
    display: grid;
    gap: 16px;
    padding: 16px;
  }
  .provider {
    display: flex;
    align-items: center;
    gap: 14px;
  }
  .row-tile img {
    width: 100%;
    height: 100%;
    object-fit: contain;
  }
  .copy {
    display: grid;
    flex: 1;
    gap: 2px;
    min-width: 0;
  }
  .name {
    font-size: var(--fs-body-app);
    font-weight: 500;
    letter-spacing: 0;
    line-height: 20px;
  }
  .site .name {
    font-weight: 600;
  }
  .copy .help,
  .none .help {
    margin: 0;
  }
  h2 {
    margin-bottom: 8px;
    padding-inline: 16px;
    color: var(--muted);
    font-size: var(--fs-body-sm);
    font-weight: 600;
    line-height: 18px;
  }
  .setting {
    display: flex;
    align-items: center;
    gap: 14px;
    padding: 14px 16px;
    cursor: pointer;
  }
  .none {
    display: grid;
    gap: 4px;
    padding: 16px;
  }
  .message {
    display: flex;
    align-items: flex-start;
    gap: 8px;
    font-size: var(--fs-body);
    line-height: 20px;
  }
  .message span {
    min-width: 0;
    overflow-wrap: anywhere;
  }
  .message :global(svg) {
    margin-top: 2px;
  }
  .group .message {
    margin-top: 10px;
    padding-inline: 16px;
  }
  .bad {
    color: var(--danger);
  }
  .ok {
    color: var(--good);
  }
  footer {
    display: flex;
    flex: none;
    align-items: center;
    padding: 4px 8px 4px 16px;
    border-top: 1px solid var(--hairline);
    color: var(--muted);
    font-size: var(--fs-body-sm);
  }
  .space {
    flex: 1;
  }
  .icon,
  .quiet {
    min-height: 40px;
    border-radius: var(--radius);
    color: var(--muted);
    transition:
      background-color 150ms,
      color 150ms;
  }
  .icon {
    display: grid;
    flex: none;
    place-items: center;
    width: 40px;
  }
  .quiet {
    padding: 0 10px;
    font-weight: 500;
  }
  .icon:hover:not(:disabled),
  .quiet:hover {
    background: var(--surface-2);
    color: var(--text);
  }
  .icon:disabled {
    cursor: default;
    opacity: 0.6;
  }
</style>
