<script lang="ts">
  import { tick } from "svelte";
  import { api, messageOf } from "../api";

  let {
    notice = "",
    onsignin,
  }: {
    /** Why the person is here again, when they didn't sign out themselves. */
    notice?: string;
    onsignin: (username: string) => void;
  } = $props();

  let username = $state("");
  let password = $state("");
  let busy = $state(false);
  let error = $state("");
  let passwordInput = $state<HTMLInputElement>();

  async function login(event: SubmitEvent) {
    event.preventDefault();
    if (busy) return;
    const data = { username, password };
    password = "";
    error = "";
    busy = true;
    try {
      onsignin((await api("login", data)).username);
    } catch (e) {
      error = messageOf(e);
      busy = false;
      await tick();
      passwordInput?.focus();
    } finally {
      busy = false;
    }
  }
</script>

<main>
  <div class="content">
    <img class="logo" src="/favicon.svg" alt="Cloudstream" width="48" height="48" />
    <h1>Sign in to Cloudstream Hub</h1>
    <p class="intro">Use your owner account to manage the servers that sync here.</p>
    {#if notice && !error}<p class="notice" role="status">{notice}</p>{/if}
    <form onsubmit={login}>
      <label
        >Username<input
          bind:value={username}
          autocomplete="username"
          autocapitalize="none"
          spellcheck="false"
          required
          maxlength="64"
          readonly={busy}
        /></label
      >
      <label
        >Password<input
          bind:this={passwordInput}
          bind:value={password}
          type="password"
          autocomplete="current-password"
          required
          maxlength="256"
          readonly={busy}
          aria-describedby={error ? "sign-in-error" : undefined}
        /></label
      >
      {#if error}<p class="error" id="sign-in-error" role="alert">{error}</p>{/if}
      <button class="btn primary" disabled={busy}>{busy ? "Signing in…" : "Sign in"}</button>
    </form>
  </div>
</main>

<style>
  main {
    min-height: 100dvh;
    display: grid;
    place-items: center;
    padding: 32px 24px;
  }
  .content {
    width: 100%;
    max-width: 420px;
  }
  h1 {
    margin-bottom: 12px;
    font-size: var(--fs-headline);
    letter-spacing: -0.025em;
  }
  .intro {
    margin-bottom: 32px;
    color: var(--muted);
  }
  .notice {
    margin-bottom: 20px;
    color: var(--warning);
    font-size: var(--fs-body);
  }
  form {
    gap: 20px;
  }
  input {
    background: var(--surface);
  }
  .btn {
    width: 100%;
    min-height: 48px;
  }
</style>
