<script lang="ts">
  import { api, type AuthSession } from "#lib/api";
  import ConfirmDialog from "#lib/components/ConfirmDialog.svelte";
  import { useSettings } from "#lib/settings/store.svelte";
  import { toasts } from "#lib/toast.svelte";
  import { createQuery } from "@tanstack/svelte-query";
  import { tick } from "svelte";
  import Group from "../ui/Group.svelte";
  import LinkRow from "../ui/LinkRow.svelte";
  import Row from "../ui/Row.svelte";
  import SettingsPage from "../ui/SettingsPage.svelte";

  const store = useSettings();
  const sessions = createQuery(() => ({ queryKey: ["auth-sessions"], queryFn: api.sessions }));
  const auth = createQuery(() => ({ queryKey: ["auth-info"], queryFn: api.authStatus }));
  const devices = $derived(
    [...(sessions.data ?? [])].sort((a, b) => Number(b.current) - Number(a.current)),
  );
  const passwordSet = $derived(!!auth.data?.passwordSet);

  const day = (at: number) =>
    new Date(at).toLocaleDateString([], { day: "numeric", month: "long", year: "numeric" });

  /** Stands in for this browser's own entry while the list can't be loaded. */
  const here: AuthSession = {
    id: "",
    name: "This browser",
    createdAt: 0,
    expiresAt: 0,
    current: true,
  };
  /** The sign-out waiting for an answer: one device, or every device. */
  let asking = $state<AuthSession | "all" | null>(null);
  let signingOut = $state(false);

  async function signOut() {
    const target = asking;
    if (!target) return;
    signingOut = true;
    try {
      if (target === "all") await api.revokeAll();
      else if (target.current) await api.logout();
      else await api.revokeSession(target.id);
      if (target === "all" || target.current) return location.reload();
      asking = null;
      toasts.show(`${target.name} was signed out`);
      await sessions.refetch();
    } catch (e) {
      asking = null;
      toasts.error(e);
    } finally {
      signingOut = false;
    }
  }

  let editingPassword = $state(false);
  let currentPassword = $state("");
  let newPassword = $state("");
  let repeated = $state("");
  let savingPassword = $state(false);
  let passwordError = $state("");

  function closePassword() {
    editingPassword = false;
    currentPassword = newPassword = repeated = passwordError = "";
  }

  async function savePassword(event: SubmitEvent) {
    event.preventDefault();
    if (newPassword !== repeated) {
      passwordError = "The two new passwords are different.";
      return;
    }
    savingPassword = true;
    passwordError = "";
    try {
      await api.setPassword(newPassword, passwordSet ? currentPassword : undefined);
      closePassword();
      toasts.show("Password saved", false, undefined, { detail: "Other devices were signed out." });
      await Promise.all([auth.refetch(), sessions.refetch()]);
    } catch (e) {
      passwordError = e instanceof Error ? e.message : "Couldn't save the password. Try again.";
    } finally {
      savingPassword = false;
    }
  }
</script>

<SettingsPage id="devices">
  {#if auth.data?.mode === "local"}
    <Group>
      <LinkRow
        href="/activate"
        label="Sign in another device"
        help="Enter the code that a TV, phone or browser shows when you open Cloudstream on it."
      />
    </Group>
  {:else if auth.data?.workerUrl}
    <Group>
      <LinkRow
        href={auth.data.workerUrl}
        external
        label="Manage account"
        help="Opens the sign-in service this server uses."
      />
    </Group>
  {/if}

  <Group
    label="Signed-in devices"
    count={sessions.data?.length}
    note="A device stays signed in for 30 days."
  >
    {#if sessions.isPending}
      <Row label="Loading devices…" />
    {:else if sessions.isError}
      <Row label="Couldn't load your devices">
        <button class="btn" onclick={store.retry}>Try again</button>
      </Row>
      <Row label={here.name}>
        <button class="btn" onclick={() => (asking = here)}>Sign out</button>
      </Row>
    {:else}
      {#each devices as device (device.id)}
        <Row
          label={device.name}
          help="{device.current ? 'This browser. ' : ''}Signed in until {day(device.expiresAt)}"
        >
          <button class="btn" aria-label="Sign out {device.name}" onclick={() => (asking = device)}
            >Sign out</button
          >
        </Row>
      {/each}
      {#if devices.length > 1}
        <Row label="Every device" help="This browser is signed out too.">
          <button class="btn danger" onclick={() => (asking = "all")}>Sign out all</button>
        </Row>
      {/if}
    {/if}
  </Group>

  {#if auth.data?.mode === "local"}
    <Group label="Password">
      <Row
        label={passwordSet ? "Password is set" : "No password"}
        help="With one, you can sign in over HTTPS or on this computer without approving from another device."
      >
        {#if !editingPassword}
          <button class="btn" onclick={() => (editingPassword = true)}
            >{passwordSet ? "Change" : "Set password"}</button
          >
        {/if}
      </Row>
      {#if editingPassword}
        <form onsubmit={savePassword}>
          <input type="text" autocomplete="username" value="cloudstream" hidden readonly />
          {#if passwordSet}
            <label
              >Current password<input
                type="password"
                autocomplete="current-password"
                bind:value={currentPassword}
                required
                maxlength="256"
                {@attach (input) => void tick().then(() => input.focus())}
              /></label
            >
          {/if}
          <label
            >New password<input
              type="password"
              autocomplete="new-password"
              bind:value={newPassword}
              required
              minlength="12"
              maxlength="256"
              {@attach (input) => {
                if (!passwordSet) void tick().then(() => input.focus());
              }}
            /><small>At least 12 characters.</small></label
          >
          <label
            >New password again<input
              type="password"
              autocomplete="new-password"
              bind:value={repeated}
              required
              minlength="12"
              maxlength="256"
              aria-invalid={!!passwordError}
              oninput={() => (passwordError = "")}
            /></label
          >
          {#if passwordError}<p class="error" role="alert">{passwordError}</p>{/if}
          <p class="consequence">Saving signs out every other device.</p>
          <div class="actions">
            <button class="btn" type="button" onclick={closePassword} disabled={savingPassword}
              >Cancel</button
            >
            <button class="btn primary" disabled={savingPassword}
              >{savingPassword ? "Saving…" : "Save password"}</button
            >
          </div>
        </form>
      {/if}
    </Group>
  {/if}
</SettingsPage>

{#if asking}
  <ConfirmDialog
    title={asking === "all"
      ? "Sign out every device?"
      : asking.current
        ? "Sign out this browser?"
        : `Sign out ${asking.name}?`}
    confirm={asking === "all" ? "Sign out all" : "Sign out"}
    busyLabel="Signing out…"
    busy={signingOut}
    onconfirm={signOut}
    oncancel={() => (asking = null)}
  >
    <p>
      {asking === "all"
        ? "Every device loses access, this browser included. Each one has to sign in again."
        : asking.current
          ? "You'll need another signed-in device, or your password, to get back in."
          : "It loses access right away, and needs to be approved again to come back."}
    </p>
  </ConfirmDialog>
{/if}

<style>
  form {
    display: grid;
    gap: 16px;
    padding: 16px;
    background: var(--surface);
  }
  form label {
    display: grid;
    gap: 6px;
    max-width: 420px;
    font-size: var(--fs-body);
    font-weight: 500;
  }
  form small {
    color: var(--muted);
    font-size: var(--fs-body-sm);
    font-weight: 400;
  }
  .error,
  .consequence {
    margin: 0;
    font-size: var(--fs-body-sm);
  }
  .error {
    color: var(--danger);
  }
  .consequence {
    color: var(--muted);
  }
  .actions {
    display: flex;
    flex-wrap: wrap;
    gap: 10px;
  }
</style>
