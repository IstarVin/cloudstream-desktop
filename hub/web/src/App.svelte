<script lang="ts">
  import { tick } from "svelte";
  import { api, isSignedOut, messageOf } from "./api";
  import Account from "./components/Account.svelte";
  import ApproveDevice from "./components/ApproveDevice.svelte";
  import Servers from "./components/Servers.svelte";
  import SignIn from "./components/SignIn.svelte";

  // Two pages, so plain links do: the Worker answers both addresses with this app.
  const servers = location.pathname === "/servers";
  const title = servers ? "Servers" : "Approve a device";

  let username = $state<string | null>(null); // null while loading, "" when signed out
  /** Why the account couldn't be loaded; nothing else can be shown then. */
  let unreachable = $state("");
  let notice = $state("");
  /** Kept here, so that a code typed before the session ended is still there after signing in again. */
  let code = $state("");
  let heading = $state<HTMLElement>();

  async function load() {
    unreachable = "";
    try {
      username = (await api("account")).username;
    } catch (e) {
      if (isSignedOut(e)) username = "";
      else unreachable = messageOf(e);
    }
  }
  void load();

  async function signedIn(name: string) {
    notice = "";
    username = name;
    await tick();
    // The button that was pressed is gone. With a mouse the code field has taken the focus by now.
    if (document.activeElement === document.body) heading?.focus({ preventScroll: true });
  }
  function signedOut(reason = "") {
    notice = reason;
    username = "";
  }
  const expired = () => signedOut("Your session has ended. Sign in again to continue.");
</script>

<svelte:head>
  <title>{username === "" ? "Sign in" : title} · Cloudstream</title>
</svelte:head>

{#if username === ""}
  <SignIn {notice} onsignin={signedIn} />
{:else}
  <main class="page">
    <img class="logo" src="/favicon.svg" alt="Cloudstream" width="48" height="48" />
    <nav aria-label="Account site">
      <a href="/" aria-current={servers ? undefined : "page"}>Devices</a>
      <a href="/servers" aria-current={servers ? "page" : undefined}>Servers</a>
    </nav>
    <div class="page-heading">
      <h1 class="page-title" tabindex="-1" bind:this={heading}>{title}</h1>
      <p>
        {servers
          ? "Each server uses its own API key to sign devices in with this account."
          : "Let a TV, phone, or browser sign in to your Cloudstream servers."}
      </p>
    </div>

    {#if unreachable}
      <div class="card">
        <p class="error" role="alert">{unreachable}</p>
        <button class="btn" onclick={load}>Try again</button>
      </div>
    {:else if username === null}
      <div class="card" role="status">
        <span class="sr-only">Loading…</span>
        <span class="bone line"></span>
        <span class="bone line long"></span>
        <span class="bone block"></span>
        <span class="bone button"></span>
      </div>
    {:else if servers}
      <Servers onexpired={expired} />
    {:else}
      <ApproveDevice bind:code onexpired={expired} />
      <Account
        {username}
        onrename={(name) => (username = name)}
        onsignout={() => {
          code = "";
          signedOut();
        }}
        onexpired={expired}
      />
    {/if}
  </main>
{/if}

<style>
  /* One task, so one column in the middle, as wide as a dialog. */
  .page {
    max-width: calc(480px + 2 * var(--gutter));
    margin: 0 auto;
    padding: calc(32px + env(safe-area-inset-top, 0px)) var(--gutter)
      calc(48px + env(safe-area-inset-bottom, 0px));
  }
  /* The app's segmented control: 40 high, with a press area of 44. */
  nav {
    display: flex;
    height: 40px;
    margin-bottom: 28px;
    padding: 3px;
    border: 1px solid var(--line);
    border-radius: 999px;
    background: rgb(255 255 255 / 0.08);
  }
  nav a {
    position: relative;
    display: grid;
    flex: 1;
    place-items: center;
    border-radius: 999px;
    color: var(--muted);
    font-size: var(--fs-body);
    font-weight: 600;
    text-decoration: none;
  }
  nav a::after {
    content: "";
    position: absolute;
    inset: -6px 0;
  }
  nav a:hover,
  nav a[aria-current] {
    color: var(--text);
  }
  nav a[aria-current] {
    background: rgb(255 255 255 / 0.14);
  }
  .page-heading {
    margin-bottom: 24px;
  }
  h1 {
    margin-bottom: 7px;
    outline: none;
  }
  .page-heading p {
    color: var(--muted);
    font-size: var(--fs-body);
  }
  /* The placeholder stands for the code field's card. */
  .bone {
    display: block;
    border-radius: var(--radius-sm);
  }
  .line {
    width: 40%;
    height: 16px;
    margin: 4px 0 8px;
  }
  .line.long {
    width: 80%;
    height: 14px;
    margin-bottom: 24px;
  }
  .block {
    height: 60px;
    border-radius: var(--radius);
  }
  .button {
    height: 48px;
    margin-top: 20px;
    border-radius: var(--radius-control);
  }
  @media (min-width: 900px) {
    .page {
      padding-top: 64px;
    }
  }
</style>
