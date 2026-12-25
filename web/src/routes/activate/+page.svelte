<script lang="ts">
  import { api, type AuthStatus, type DeviceRequest, type PendingDevice } from "#lib/api";
  import DeviceRequestChoice from "#lib/components/DeviceRequestChoice.svelte";
  import { describeAddress as describe, formatCode, watchPending } from "#lib/device-requests";
  import { replaceState } from "$app/navigation";
  import { page } from "$app/state";
  import { onMount } from "svelte";

  let info = $state<AuthStatus | null>(null);
  /**
   * A code from a QR link (`?code=`). It is never approved directly: anyone can send such a link, so the person
   * still picks the code shown on the device in front of them, as for any pending request.
   */
  const linkCode = (page.url.searchParams.get("code") ?? "").toUpperCase().replace(/[\s-]/g, "");
  let code = $state("");
  /** The pending request the link's code belongs to, found on the first poll. */
  let linked = $state<PendingDevice | null>(null);
  let polled = $state(false);
  let request = $state<DeviceRequest | null>(null);
  let result = $state<"approved" | "declined" | null>(null);
  let busy = $state(false);
  let error = $state("");
  let pending = $state<PendingDevice[]>([]);
  /** Settled here, so a slow poll doesn't bring them back. */
  let settled = $state<ReadonlySet<string>>(new Set());
  const waiting = $derived(pending.filter((r) => !settled.has(r.id)));

  const normalized = $derived(code.toUpperCase().replace(/[\s-]/g, ""));

  async function lookup(event?: SubmitEvent) {
    event?.preventDefault();
    error = "";
    busy = true;
    try {
      request = await api.lookupDevice(normalized);
    } catch (e) {
      error = e instanceof Error ? e.message : "Could not find that code.";
    } finally {
      busy = false;
    }
  }
  async function decide(approve: boolean) {
    error = "";
    busy = true;
    try {
      await api.approveDevice(normalized, approve);
      result = approve ? "approved" : "declined";
    } catch (e) {
      error = e instanceof Error ? e.message : "Could not finish. Try again.";
    } finally {
      busy = false;
    }
  }
  function another() {
    code = "";
    request = null;
    result = null;
    error = "";
  }

  onMount(() => {
    let stop: (() => void) | undefined;
    let unmounted = false;
    void (async () => {
      try {
        info = await api.authStatus();
        if (info.mode !== "local") return;
        if (unmounted) return;
        if (linkCode) {
          // Out of the address bar, so the code to pick isn't on screen.
          const url = new URL(page.url.href);
          url.searchParams.delete("code");
          replaceState(url, {});
        }
        stop = watchPending((list) => {
          pending = list;
          if (polled) return;
          polled = true;
          if (linkCode.length !== 6) return;
          linked = list.find((r) => r.choices.includes(linkCode)) ?? null;
          if (!linked)
            error = "That code expired or was already used. Request a new code on your device.";
        });
      } catch (e) {
        error = e instanceof Error ? e.message : "Could not reach the server.";
      }
    })();
    return () => {
      unmounted = true;
      stop?.();
    };
  });
</script>

<svelte:head><title>Approve a device · Cloudstream</title></svelte:head>

<section class="page" aria-labelledby="activate-heading">
  <div class="page-heading">
    <h1 class="page-title" id="activate-heading">Approve a device</h1>
    <p>Let a TV, phone, or browser sign in to this server.</p>
  </div>
  <div class="activate">
    {#if info && info.mode !== "local"}
      <p>
        This server signs devices in through your Cloudstream account. Approve codes on the account
        site instead.
      </p>
      {#if info.workerUrl}<a class="btn" href={`${info.workerUrl}/activate`}
          >Open the account site</a
        >{/if}
    {:else if result}
      <p role="status">
        {result === "approved"
          ? `${request?.deviceName ?? "The device"} is now signed in. It may take a few seconds to continue.`
          : "Declined. That device has to request a new code to try again."}
      </p>
      <button class="btn" onclick={another}>Approve another device</button>
    {:else if request}
      <p class="device">
        <b>{request.deviceName}</b> wants to sign in to {info?.serverName ?? "this server"}.
      </p>
      <dl>
        <dt>Code</dt>
        <dd class="code">{formatCode(normalized)}</dd>
        <dt>Requested from</dt>
        <dd>{describe(request.address)}</dd>
        <dt>Requested at</dt>
        <dd>
          {new Date(request.requestedAt).toLocaleTimeString([], {
            hour: "numeric",
            minute: "2-digit",
          })}
        </dd>
      </dl>
      <p class="warning">
        Approve only if this code is on a screen in front of you. Anyone who gets approved can use
        this server for 30 days.
      </p>
      <div class="actions">
        <button class="btn primary" onclick={() => decide(true)} disabled={busy}>Approve</button>
        <button class="btn" onclick={() => decide(false)} disabled={busy}>Decline</button>
      </div>
    {:else if info && linkCode.length === 6 && !polled && !error}
      <p role="status">Loading…</p>
    {:else if info && linked && !settled.has(linked.id)}
      <section class="pending" aria-label="Waiting to sign in">
        <DeviceRequestChoice
          request={linked}
          headingId="linked-request"
          onfinish={() => linked && (settled = new Set([...settled, linked.id]))}
        />
      </section>
      <p class="warning">
        Only pick a code if that device is in front of you. If someone sent you this link, decline.
      </p>
    {:else if info}
      {#each waiting as r (r.id)}
        <section class="pending" aria-label="Waiting to sign in">
          <DeviceRequestChoice
            request={r}
            headingId={`pending-${r.id}`}
            onfinish={() => (settled = new Set([...settled, r.id]))}
          />
        </section>
      {/each}
      <p>
        {waiting.length ? "Or enter" : "Enter"} the six-character code shown on your TV, phone, or browser.
      </p>
      <form onsubmit={lookup}>
        <label
          >Device code<input
            bind:value={code}
            class="code"
            autocomplete="off"
            autocapitalize="characters"
            spellcheck="false"
            maxlength="8"
            required
            disabled={busy}
          /></label
        >
        <button class="btn primary" disabled={busy || normalized.length !== 6}
          >{busy ? "Checking…" : "Continue"}</button
        >
      </form>
    {:else if !error}
      <p role="status">Loading…</p>
    {/if}
    {#if error}<p class="error" role="alert">{error}</p>{/if}
  </div>
</section>

<style>
  .activate {
    max-width: 440px;
  }
  .activate p {
    color: var(--muted);
    line-height: 1.6;
    margin: 0 0 20px;
  }
  .pending {
    padding: 16px;
    margin-bottom: 20px;
    background: var(--surface);
    border: 1px solid var(--line);
    border-radius: var(--radius);
  }
  .device {
    color: var(--text);
    overflow-wrap: anywhere;
  }
  dl {
    display: grid;
    grid-template-columns: auto 1fr;
    gap: 8px 20px;
    margin: 0 0 20px;
  }
  dt {
    color: var(--muted);
  }
  dd {
    margin: 0;
    overflow-wrap: anywhere;
  }
  .code {
    font-weight: 700;
    letter-spacing: 0.1em;
    font-variant-numeric: tabular-nums;
    text-transform: uppercase;
  }
  input.code {
    font-size: var(--fs-title-lg);
    min-height: 52px;
  }
  .warning {
    color: var(--text);
  }
  form,
  label {
    display: grid;
    gap: 8px;
  }
  form {
    gap: 20px;
  }
  label {
    font-size: var(--fs-body);
    font-weight: 600;
  }
  .actions {
    display: flex;
    flex-wrap: wrap;
    gap: 12px;
  }
  .btn {
    min-height: 48px;
    justify-content: center;
  }
  .actions .btn {
    flex: 1 1 140px;
  }
  .error {
    color: var(--danger);
  }
</style>
