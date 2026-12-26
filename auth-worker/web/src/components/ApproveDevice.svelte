<script lang="ts">
  import { Check, MonitorSmartphone, X } from "@lucide/svelte";
  import { tick } from "svelte";
  import { api, ApiError, isSignedOut, messageOf } from "../api";
  import CodeField from "./CodeField.svelte";

  type Outcome = "approved" | "declined" | "failed";

  // The code, the device it belongs to, and how it ended: one card that changes, like the app's own /activate page.
  let { code = $bindable(""), onexpired }: { code?: string; onexpired: () => void } = $props();

  let field = $state<ReturnType<typeof CodeField>>();
  let request = $state<{ serverName: string; deviceName: string } | null>(null);
  let result = $state<{ outcome: Outcome; title: string; text: string } | null>(null);
  let busy = $state(false);
  let error = $state("");

  const normalized = $derived(code.toUpperCase());

  async function lookup(event?: SubmitEvent) {
    event?.preventDefault();
    if (busy || normalized.length !== 6) return;
    error = "";
    busy = true;
    try {
      request = await api<{ serverName: string; deviceName: string }>("device/lookup", {
        userCode: normalized,
      });
    } catch (e) {
      if (isSignedOut(e)) return onexpired();
      error = messageOf(e);
      void field?.focus();
    } finally {
      busy = false;
    }
  }

  async function decide(approve: boolean) {
    const name = request?.deviceName ?? "The device";
    error = "";
    busy = true;
    try {
      await api("device/approve", { userCode: normalized, approve });
      result = approve
        ? {
            outcome: "approved",
            title: `${name} is approved`,
            text: "It signs in by itself in a few seconds.",
          }
        : {
            outcome: "declined",
            title: `${name} was declined`,
            text: "That device has to request a new code to try again.",
          };
    } catch (e) {
      if (isSignedOut(e)) return onexpired();
      // 410: the code expired or was used meanwhile, so another try can't work.
      if (e instanceof ApiError && e.status === 410)
        result = { outcome: "failed", title: `${name} wasn't signed in`, text: e.message };
      else error = messageOf(e);
    } finally {
      busy = false;
    }
  }

  async function another() {
    code = "";
    request = null;
    result = null;
    error = "";
    await tick();
    void field?.focus();
  }

  /** What was pressed is gone, so the focus goes to what took its place, and never to a button that decides. */
  const focusHeading = (el: HTMLElement) =>
    el.querySelector<HTMLElement>("h2")?.focus({ preventScroll: true });
</script>

{#if result}
  <div class="card result {result.outcome}" {@attach focusHeading}>
    <span class="mark" aria-hidden="true">
      {#if result.outcome === "approved"}<Check size={28} strokeWidth={2.2} />
      {:else}<X size={28} strokeWidth={2.2} />{/if}
    </span>
    <h2 tabindex="-1" aria-describedby="result-text">{result.title}</h2>
    <p class="help" id="result-text">{result.text}</p>
    <button class="btn" onclick={another}
      >{result.outcome === "approved" ? "Approve another device" : "Enter another code"}</button
    >
  </div>
{:else if request}
  <section class="card" aria-labelledby="review-heading" {@attach focusHeading}>
    <div class="heading">
      <span class="row-tile" aria-hidden="true"
        ><MonitorSmartphone size={20} strokeWidth={1.8} /></span
      >
      <div class="words">
        <h2 id="review-heading" tabindex="-1">{request.deviceName} wants to sign in</h2>
        <p>Server: {request.serverName}</p>
      </div>
    </div>
    <p class="code">
      <span class="sr-only">Code</span>
      {normalized.slice(0, 3)}
      {normalized.slice(3)}
    </p>
    <p class="help">
      Approve only if this code is on a screen in front of you. Anyone who gets approved can use
      this server for 30 days.
    </p>
    {#if error}<p class="error" role="alert">{error}</p>{/if}
    <div class="dialog-actions">
      <button class="btn" onclick={() => decide(false)} disabled={busy}>Decline</button>
      <button class="btn primary" onclick={() => decide(true)} disabled={busy}>Approve</button>
    </div>
  </section>
{:else}
  <form class="card" onsubmit={lookup}>
    <label for="device-code">Device code</label>
    <p class="help" id="device-code-help">
      Enter the six-character code shown on your TV, phone, or browser.
    </p>
    <CodeField
      bind:this={field}
      bind:value={
        () => code,
        (v) => {
          if (v !== code) error = "";
          code = v;
        }
      }
      id="device-code"
      describedby={error ? "device-code-error device-code-help" : "device-code-help"}
      invalid={!!error && !!code}
      readonly={busy}
      autofocus
      oncomplete={lookup}
    />
    {#if error}<p class="error" id="device-code-error" role="alert">{error}</p>{/if}
    <button class="btn primary" disabled={busy || normalized.length !== 6}
      >{busy ? "Checking…" : "Continue"}</button
    >
  </form>
{/if}

<style>
  form {
    display: block;
  }
  label {
    display: block;
    font-size: var(--fs-title);
    font-weight: 600;
    line-height: 24px;
  }
  .help {
    color: var(--muted);
    font-size: var(--fs-body);
  }
  label + .help {
    margin: 4px 0 20px;
  }
  /* Half-transparent white looks like a pressed button; this looks like one that waits for the code. */
  form .btn:disabled {
    background: var(--surface-3);
    color: var(--muted);
    opacity: 1;
  }
  .error {
    margin-top: 12px;
  }
  .heading {
    display: flex;
    align-items: flex-start;
    gap: 12px;
  }
  .words {
    min-width: 0;
    overflow-wrap: anywhere;
  }
  h2 {
    font-size: var(--fs-title);
    font-weight: 600;
    line-height: 24px;
    text-wrap: balance;
    outline: none;
  }
  .words p {
    margin-top: 2px;
    color: var(--muted);
    font-size: var(--fs-body-sm);
    line-height: 18px;
  }
  .code {
    margin: 20px 0 16px;
    padding: 16px 12px;
    border-radius: var(--radius);
    background: var(--surface-2);
    font-size: 32px;
    font-weight: 700;
    letter-spacing: 0.08em;
    line-height: 1.2;
    font-variant-numeric: tabular-nums;
    text-align: center;
  }
  .dialog-actions {
    margin-top: 20px;
  }
  .result {
    display: grid;
    justify-items: center;
    padding-top: 32px;
    text-align: center;
  }
  .result h2 {
    font-size: var(--fs-title-lg);
    line-height: 1.2;
    overflow-wrap: anywhere;
  }
  .result .help {
    margin-top: 6px;
    text-wrap: balance;
  }
  .result .btn {
    margin-top: 28px;
  }
  .mark {
    --tone: var(--danger);
    display: grid;
    place-items: center;
    width: 60px;
    height: 60px;
    margin-bottom: 16px;
    border-radius: 50%;
    background: color-mix(in srgb, var(--tone) 14%, transparent);
    color: var(--tone);
  }
  .approved .mark {
    --tone: var(--good);
  }
  .declined .mark {
    --tone: var(--muted);
  }
</style>
