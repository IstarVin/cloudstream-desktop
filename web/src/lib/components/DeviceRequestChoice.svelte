<script lang="ts">
  import type { Snippet } from "svelte";
  import { api, ApiError, type PendingDevice } from "../api";
  import { describeAddress, formatCode } from "../device-requests";

  let {
    request,
    headingId,
    onfinish,
    extra,
    inDialog = false,
  }: {
    request: PendingDevice;
    headingId: string;
    /** The request is settled (signed in, declined, or no longer valid) and can be removed from view. */
    onfinish: () => void;
    /** More buttons beside Decline, such as "Not now". */
    extra?: Snippet;
    /** Inside a `.dialog-content`: the text scrolls and the buttons are the dialog's. */
    inDialog?: boolean;
  } = $props();

  let phase = $state<"choose" | "signedIn" | "failed">("choose");
  let busy = $state(false);
  let message = $state("");

  const time = $derived(
    new Date(request.requestedAt).toLocaleTimeString([], { hour: "numeric", minute: "2-digit" }),
  );

  $effect(() => {
    if (phase !== "signedIn") return;
    const timer = setTimeout(onfinish, 2500);
    return () => clearTimeout(timer);
  });

  async function pick(code: string) {
    busy = true;
    message = "";
    try {
      const res = await api.confirmDevice(request.id, code);
      message = `${res.deviceName || request.deviceName} is signed in.`;
      phase = "signedIn";
    } catch (e) {
      message = e instanceof Error ? e.message : "Could not finish. Try again.";
      // 410: the pick was wrong or the request is gone; the server has already declined it.
      if (e instanceof ApiError && e.status === 410) phase = "failed";
    } finally {
      busy = false;
    }
  }

  async function decline() {
    busy = true;
    message = "";
    try {
      await api.declineDevice(request.id);
      onfinish();
    } catch (e) {
      message = e instanceof Error ? e.message : "Could not decline. Try again.";
      if (e instanceof ApiError && e.status === 410) phase = "failed";
    } finally {
      busy = false;
    }
  }
</script>

<div class={["request", { "in-dialog": inDialog }]}>
  <div class={{ "dialog-body": inDialog }}>
    <p class="who" id={headingId} tabindex="-1">
      <b>{request.deviceName}</b> wants to sign in · from {describeAddress(request.address)} · {time}
    </p>
    {#if phase === "signedIn"}
      <p class="status" role="status">{message}</p>
    {:else if phase === "failed"}
      <p class="error" role="alert">{message}</p>
    {:else}
      <p class="help">Pick the code shown on that device.</p>
      <div class="choices" role="group" aria-label="Codes">
        {#each request.choices as choice (choice)}
          <button class="choice" onclick={() => pick(choice)} disabled={busy}
            >{formatCode(choice)}</button
          >
        {/each}
      </div>
      <p class="note">Picking the right code lets that device use this server for 30 days.</p>
      {#if message}<p class="error" role="alert">{message}</p>{/if}
    {/if}
  </div>
  {#if phase !== "signedIn"}
    <div class={inDialog ? "dialog-actions" : "actions"}>
      {#if phase === "failed"}
        <button class="btn" onclick={onfinish}>Close</button>
      {:else}
        <button class="btn" onclick={decline} disabled={busy}>Decline</button>
        {@render extra?.()}
      {/if}
    </div>
  {/if}
</div>

<style>
  /* The text and the buttons take their places in the dialog's column. */
  .in-dialog {
    display: contents;
  }
  .request p {
    margin: 0 0 16px;
    line-height: 1.5;
  }
  /* The dialog spaces its buttons itself. */
  .in-dialog p:last-child {
    margin-bottom: 0;
  }
  .who {
    color: var(--text);
    overflow-wrap: anywhere;
    outline: none;
  }
  .help,
  .note {
    color: var(--muted);
  }
  .note {
    font-size: var(--fs-body);
  }
  .status {
    color: var(--good);
  }
  .error {
    color: var(--danger);
  }
  .choices {
    display: grid;
    grid-template-columns: repeat(auto-fit, minmax(120px, 1fr));
    gap: 12px;
    margin-bottom: 16px;
  }
  .choice {
    min-height: 64px;
    font: inherit;
    font-size: var(--fs-title-lg);
    font-weight: 700;
    letter-spacing: 0.1em;
    font-variant-numeric: tabular-nums;
    color: var(--text);
    background: var(--surface-2);
    border: 1px solid var(--line);
    border-radius: var(--radius);
    cursor: pointer;
  }
  .choice:hover:not(:disabled) {
    background: var(--surface-3);
  }
  .choice:focus-visible {
    outline: 2px solid var(--accent);
    outline-offset: 2px;
  }
  .choice:disabled {
    opacity: 0.6;
    cursor: default;
  }
  .actions {
    display: flex;
    flex-wrap: wrap;
    gap: 12px;
  }
  .actions :global(.btn) {
    flex: 1 1 120px;
    min-height: 48px;
    justify-content: center;
  }
</style>
