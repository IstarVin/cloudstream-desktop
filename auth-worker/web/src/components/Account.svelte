<script lang="ts">
  import { KeyRound, MonitorSmartphone, UserRound } from "@lucide/svelte";
  import { tick } from "svelte";
  import { api, ApiError, isSignedOut, messageOf } from "../api";
  import ConfirmDialog from "./ConfirmDialog.svelte";

  // The owner account, as a group of rows like the ones in the app's settings.
  let {
    username,
    onrename,
    onsignout,
    onexpired,
  }: {
    username: string;
    onrename: (username: string) => void;
    onsignout: () => void;
    onexpired: () => void;
  } = $props();

  let busy = $state(false);
  /** What was just done, or why it wasn't. */
  let message = $state("");
  let failed = $state(false);
  let asking = $state(false);

  let editing = $state(false);
  let name = $state("");
  let currentPassword = $state("");
  let newPassword = $state("");
  let repeated = $state("");
  let formError = $state("");
  let changeButton = $state<HTMLButtonElement>();

  function say(text: string, isError = false) {
    message = text;
    failed = isError;
  }

  async function signOut() {
    say("");
    busy = true;
    try {
      await api("logout", {});
      onsignout();
    } catch (e) {
      if (isSignedOut(e)) onsignout();
      else say(messageOf(e), true);
    } finally {
      busy = false;
    }
  }

  async function signOutAll() {
    say("");
    busy = true;
    try {
      await api("revoke-all", {});
      say("Every device will be signed out within a minute.");
    } catch (e) {
      if (isSignedOut(e)) return onexpired();
      say(messageOf(e), true);
    } finally {
      busy = false;
      asking = false;
    }
  }

  function edit() {
    say("");
    name = username;
    editing = true;
  }
  async function closeForm() {
    editing = false;
    currentPassword = newPassword = repeated = formError = "";
    await tick();
    changeButton?.focus();
  }
  async function save(event: SubmitEvent) {
    event.preventDefault();
    if (newPassword !== repeated) {
      formError = "The two new passwords are different.";
      return;
    }
    formError = "";
    busy = true;
    try {
      const saved = await api("account", {
        username: name,
        currentPassword,
        password: newPassword,
      });
      onrename(saved.username);
      say("Saved. Every device will be signed out within a minute.");
      busy = false;
      await closeForm();
    } catch (e) {
      if (isSignedOut(e)) return onexpired();
      formError =
        e instanceof ApiError && e.status === 401 ? "The current password is wrong." : messageOf(e);
    } finally {
      busy = false;
    }
  }
</script>

<section aria-labelledby="account-label">
  <h2 class="label" id="account-label">Account</h2>
  <div class="rows-card">
    <div class="row">
      <span class="row-tile" aria-hidden="true"><UserRound size={20} strokeWidth={1.8} /></span>
      <span class="copy">
        <span class="name">{username}</span>
        <span class="help">Signed in on this browser</span>
      </span>
      <button class="btn" onclick={signOut} disabled={busy}>Sign out</button>
    </div>
    <div class="row">
      <span class="row-tile" aria-hidden="true"><KeyRound size={20} strokeWidth={1.8} /></span>
      <span class="copy">
        <span class="name">Username and password</span>
        <span class="help">Changing them signs out every device.</span>
      </span>
      {#if !editing}<button
          class="btn"
          bind:this={changeButton}
          aria-label="Change username and password"
          onclick={edit}
          disabled={busy}>Change</button
        >{/if}
    </div>
    {#if editing}
      <form onsubmit={save}>
        <label
          >Username<input
            bind:value={name}
            autocomplete="username"
            autocapitalize="none"
            spellcheck="false"
            required
            maxlength="64"
            {@attach (input) => input.focus()}
          /></label
        >
        <label
          >Current password<input
            bind:value={currentPassword}
            type="password"
            autocomplete="current-password"
            required
            maxlength="256"
          /></label
        >
        <label
          >New password<input
            bind:value={newPassword}
            type="password"
            autocomplete="new-password"
            required
            minlength="12"
            maxlength="256"
            aria-describedby="password-help"
          /><small id="password-help">At least 12 characters.</small></label
        >
        <label
          >New password again<input
            bind:value={repeated}
            type="password"
            autocomplete="new-password"
            required
            minlength="12"
            maxlength="256"
          /></label
        >
        {#if formError}<p class="error" role="alert">{formError}</p>{/if}
        <div class="dialog-actions">
          <button class="btn" type="button" onclick={closeForm} disabled={busy}>Cancel</button>
          <button class="btn primary" disabled={busy}>{busy ? "Saving…" : "Save"}</button>
        </div>
      </form>
    {/if}
    <div class="row">
      <span class="row-tile" aria-hidden="true"
        ><MonitorSmartphone size={20} strokeWidth={1.8} /></span
      >
      <span class="copy">
        <span class="name">Every device</span>
        <span class="help">You stay signed in here.</span>
      </span>
      <button class="btn danger" onclick={() => (asking = true)} disabled={busy}
        >Sign out all</button
      >
    </div>
  </div>
  <p class={["message", { failed }]} role="status">{message}</p>
</section>

{#if asking}
  <ConfirmDialog
    title="Sign out every device?"
    confirm="Sign out all"
    busyLabel="Signing out…"
    {busy}
    onconfirm={signOutAll}
    oncancel={() => (asking = false)}
  >
    <p>
      Every device on all your servers loses access within a minute. Each one has to sign in again.
    </p>
  </ConfirmDialog>
{/if}

<style>
  section {
    margin-top: 32px;
  }
  .label {
    margin-bottom: 8px;
    padding-inline: 16px;
    color: var(--muted);
    font-size: var(--fs-body-sm);
    font-weight: 600;
    letter-spacing: 0;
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
  .help {
    color: var(--muted);
    font-size: var(--fs-body);
  }
  form {
    gap: 16px;
    padding: 16px;
  }
  small {
    color: var(--muted);
    font-size: var(--fs-body-sm);
    font-weight: 400;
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
