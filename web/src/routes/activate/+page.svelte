<script lang="ts">
  import { api, ApiError, type AuthStatus, type DeviceRequest, type PendingDevice } from "#lib/api";
  import CodeField from "#lib/components/CodeField.svelte";
  import DeviceRequestChoice from "#lib/components/DeviceRequestChoice.svelte";
  import DeviceRequestHeading from "#lib/components/DeviceRequestHeading.svelte";
  import { formatCode, watchPending } from "#lib/device-requests";
  import { replaceState } from "$app/navigation";
  import { page } from "$app/state";
  import { ArrowLeft, Check, TriangleAlert, X } from "@lucide/svelte";
  import { onMount, tick } from "svelte";

  type Outcome = "approved" | "declined" | "failed";

  let info = $state<AuthStatus | null>(null);
  /** Why the server's sign-in mode couldn't be loaded; nothing else can be shown then. */
  let unreachable = $state("");
  /**
   * A code from a QR link (`?code=`). It is never approved directly: anyone can send such a link, so the person
   * still picks the code shown on the device in front of them, as for any pending request.
   */
  const linkCode = (page.url.searchParams.get("code") ?? "").toUpperCase().replace(/[\s-]/g, "");
  let code = $state("");
  let field = $state<ReturnType<typeof CodeField>>();
  let heading = $state<HTMLElement>();
  /** The pending request the link's code belongs to, found on the first poll. */
  let linked = $state<PendingDevice | null>(null);
  let polled = $state(false);
  let request = $state<DeviceRequest | null>(null);
  let result = $state<{ outcome: Outcome; title: string; text: string } | null>(null);
  let busy = $state(false);
  let error = $state("");
  let pending = $state<PendingDevice[]>([]);
  /** Settled here, so a slow poll doesn't bring them back. */
  let settled = $state<ReadonlySet<string>>(new Set());
  const waiting = $derived(pending.filter((r) => !settled.has(r.id)));

  /** Whether something is waiting is known, or took too long to find out. */
  let ready = $state(false);
  /** Nothing was waiting, so the code field came first. It stays there when a request arrives, for whoever is typing. */
  let fieldFirst = $state(false);
  let fieldOpened = $state(false);
  const showField = $derived(fieldFirst || fieldOpened || !waiting.length || !!error);

  const normalized = $derived(code.toUpperCase());

  async function lookup(event?: SubmitEvent) {
    event?.preventDefault();
    if (busy || normalized.length !== 6) return;
    error = "";
    busy = true;
    try {
      request = await api.lookupDevice(normalized);
    } catch (e) {
      error = e instanceof Error ? e.message : "Could not find that code.";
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
      await api.approveDevice(normalized, approve);
      finish(name, approve ? "approved" : "declined");
    } catch (e) {
      const message = e instanceof Error ? e.message : "Could not finish. Try again.";
      // 410: the code expired or was used meanwhile, so another try can't work.
      if (e instanceof ApiError && e.status === 410) finish(name, "failed", message);
      else error = message;
    } finally {
      busy = false;
    }
  }
  /** The request is over, whichever way it was answered. */
  function finish(name: string, outcome: Outcome, message = "", id?: string) {
    const over = id ?? pending.find((r) => r.choices.includes(normalized))?.id;
    if (over) settled = new Set([...settled, over]);
    const [title, text] = {
      approved: [`${name} is signed in`, "It may take a few seconds to continue."],
      declined: [`${name} was declined`, "That device has to request a new code to try again."],
      failed: [`${name} wasn't signed in`, message],
    }[outcome];
    result = { outcome, title, text };
  }
  async function openField() {
    fieldOpened = true;
    await tick();
    void field?.focus();
  }
  async function another() {
    code = "";
    request = null;
    result = null;
    error = "";
    fieldOpened = false;
    fieldFirst = !waiting.length;
    await tick();
    if (field) void field.focus();
    else heading?.focus({ preventScroll: true });
  }

  let stop: (() => void) | undefined;
  let patience: ReturnType<typeof setTimeout> | undefined;
  let unmounted = false;

  function begin() {
    if (ready) return;
    ready = true;
    fieldFirst = !waiting.length;
  }

  async function load() {
    unreachable = "";
    try {
      info = await api.authStatus();
    } catch (e) {
      unreachable = e instanceof Error ? e.message : "Could not reach the server.";
      return;
    }
    if (info.mode !== "local" || unmounted) return;
    if (linkCode) {
      // Out of the address bar, so the code to pick isn't on screen.
      const url = new URL(page.url.href);
      url.searchParams.delete("code");
      replaceState(url, {});
    }
    patience = setTimeout(begin, linkCode ? 8000 : 1500);
    stop = watchPending((list) => {
      pending = list;
      if (!polled) {
        polled = true;
        if (linkCode.length === 6) {
          linked = list.find((r) => r.choices.includes(linkCode)) ?? null;
          if (!linked)
            error = "That code expired or was already used. Request a new code on your device.";
        }
      }
      begin();
      if (!waiting.length) fieldFirst = true;
    });
  }

  onMount(() => {
    void load();
    return () => {
      unmounted = true;
      clearTimeout(patience);
      stop?.();
    };
  });

  /** What was pressed is gone, so the focus goes to what took its place, and never to a button that decides. */
  const focusHeading = (el: HTMLElement) =>
    el.querySelector<HTMLElement>("h2")?.focus({ preventScroll: true });
</script>

<svelte:head><title>Approve a device · Cloudstream</title></svelte:head>

{#snippet choice(r: PendingDevice, headingId: string)}
  <section class="card" aria-labelledby={headingId}>
    <DeviceRequestChoice
      request={r}
      {headingId}
      onfinish={() => finish(r.deviceName, "declined", "", r.id)}
      onoutcome={(outcome, message) => finish(r.deviceName, outcome, message, r.id)}
    />
  </section>
{/snippet}

{#snippet codeForm()}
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
      autofocus={fieldFirst}
      oncomplete={lookup}
    />
    {#if error}<p class="error" id="device-code-error" role="alert">{error}</p>{/if}
    <button class="btn primary" disabled={busy || normalized.length !== 6}
      >{busy ? "Checking…" : "Continue"}</button
    >
  </form>
{/snippet}

<section class="page" aria-labelledby="activate-heading">
  <a class="back" href="/settings/devices"
    ><ArrowLeft size={18} strokeWidth={1.8} aria-hidden="true" /> Back to devices</a
  >
  <div class="page-heading">
    <h1 class="page-title" id="activate-heading" tabindex="-1" bind:this={heading}>
      Approve a device
    </h1>
    <p>Let a TV, phone, or browser sign in to this server.</p>
  </div>

  <div class="stack">
    {#if unreachable}
      <div class="card">
        <p class="error" role="alert">{unreachable}</p>
        <button class="btn" onclick={load}>Try again</button>
      </div>
    {:else if info && info.mode !== "local"}
      <div class="card">
        <p class="help">
          This server signs devices in through your Cloudstream account. Approve codes on the
          account site instead.
        </p>
        {#if info.workerUrl}<a class="btn primary" href={`${info.workerUrl}/activate`}
            >Open the account site</a
          >{/if}
      </div>
    {:else if result}
      <div class="card result {result.outcome}" {@attach focusHeading}>
        <span class="mark" aria-hidden="true">
          {#if result.outcome === "approved"}<Check size={28} strokeWidth={2.2} />
          {:else}<X size={28} strokeWidth={2.2} />{/if}
        </span>
        <h2 tabindex="-1" aria-describedby="activate-result">{result.title}</h2>
        <p class="help" id="activate-result">{result.text}</p>
        <div class="dialog-actions">
          <button class="btn" onclick={another}>Approve another device</button>
          <a class="btn primary" href="/settings/devices">Done</a>
        </div>
      </div>
    {:else if request}
      <section class="card" aria-labelledby="review-heading" {@attach focusHeading}>
        <DeviceRequestHeading {request} id="review-heading" />
        <p class="code">
          <span class="sr-only">Code</span>
          {formatCode(normalized)}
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
    {:else if !info || !ready}
      <div class="card" role="status">
        <span class="sr-only">Loading…</span>
        <span class="bone line"></span>
        <span class="bone line long"></span>
        <span class="bone block"></span>
        <span class="bone button"></span>
      </div>
    {:else if linked && !settled.has(linked.id)}
      <p class="warning">
        <TriangleAlert size={20} strokeWidth={1.8} aria-hidden="true" />
        <span
          >Only pick a code if that device is in front of you. If someone sent you this link,
          decline.</span
        >
      </p>
      {@render choice(linked, "linked-request")}
    {:else}
      {#if fieldFirst}{@render codeForm()}{/if}
      {#each waiting as r (r.id)}
        {@render choice(r, `pending-${r.id}`)}
      {/each}
      {#if !fieldFirst && showField}
        {@render codeForm()}
      {:else if !fieldFirst}
        <button class="link-btn" onclick={openField}>Enter a code instead</button>
      {:else if !waiting.length}
        <p class="note">A device that asks to sign in also shows up here by itself.</p>
      {/if}
      <p class="sr-only" role="status">
        {waiting.map((r) => `${r.deviceName} wants to sign in.`).join(" ")}
      </p>
    {/if}
  </div>
</section>

<style>
  /* One task, so one column in the middle, as wide as a dialog. */
  .page {
    max-width: calc(480px + 2 * var(--gutter));
  }
  .back {
    display: inline-flex;
    align-items: center;
    gap: 8px;
    min-height: 44px;
    margin-bottom: 8px;
    color: var(--muted);
  }
  .back:hover {
    color: var(--text);
  }
  .page-heading {
    margin-bottom: 24px;
  }
  h1 {
    outline: none;
  }
  .stack {
    display: grid;
    gap: 16px;
  }
  .card {
    min-width: 0;
    padding: 20px;
    border-radius: var(--radius-card);
    background: var(--surface);
  }
  p {
    margin: 0;
    line-height: 1.5;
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
  .card > .btn {
    width: 100%;
    min-height: 48px;
    margin-top: 20px;
  }
  /* Half-transparent white looks like a pressed button; this looks like one that waits for the code. */
  .btn.primary:disabled {
    background: var(--surface-3);
    color: var(--muted);
    opacity: 1;
  }
  .error {
    color: var(--danger);
    font-size: var(--fs-body);
  }
  form .error {
    margin-top: 12px;
  }
  .note {
    color: var(--muted);
    font-size: var(--fs-body-sm);
    text-align: center;
  }
  .link-btn {
    justify-self: center;
  }
  .warning {
    display: flex;
    gap: 12px;
    padding: 0 4px;
    font-size: var(--fs-body);
  }
  .warning :global(svg) {
    color: var(--warning);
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
  .code ~ .error {
    margin-top: 12px;
  }
  .card > .dialog-actions {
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
    overflow-wrap: anywhere;
    outline: none;
  }
  .result h2,
  .result .help {
    text-wrap: balance;
  }
  .result .help {
    margin-top: 6px;
  }
  .result .dialog-actions {
    width: 100%;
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
  .bone.button {
    height: 48px;
    margin-top: 20px;
    border-radius: var(--radius-control);
  }
</style>
