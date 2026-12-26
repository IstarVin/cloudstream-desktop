<script lang="ts">
  import type { Snippet } from "svelte";
  import { api, ApiError, type PendingDevice } from "../api";
  import { formatCode } from "../device-requests";
  import DeviceRequestHeading from "./DeviceRequestHeading.svelte";

  let {
    request,
    headingId,
    onfinish,
    onoutcome,
    extra,
    inDialog = false,
  }: {
    request: PendingDevice;
    headingId: string;
    /** The request is settled (signed in, declined, or no longer valid) and can be removed from view. */
    onfinish: () => void;
    /** Takes over saying how it ended; without it the result shows here, until `onfinish`. */
    onoutcome?: (outcome: "approved" | "declined" | "failed", message: string) => void;
    /** More buttons beside Decline, such as "Not now". */
    extra?: Snippet;
    /** Inside a `.dialog-content`: the text scrolls and the buttons are the dialog's. */
    inDialog?: boolean;
  } = $props();

  let phase = $state<"choose" | "signedIn" | "failed">("choose");
  let busy = $state(false);
  let message = $state("");

  $effect(() => {
    if (phase !== "signedIn") return;
    const timer = setTimeout(onfinish, 2500);
    return () => clearTimeout(timer);
  });

  async function pick(code: string) {
    // Kept, because the list may drop this request before the answer is here.
    const tell = onoutcome;
    busy = true;
    message = "";
    try {
      const res = await api.confirmDevice(request.id, code);
      message = `${res.deviceName || request.deviceName} is signed in.`;
      if (tell) tell("approved", message);
      else phase = "signedIn";
    } catch (e) {
      message = e instanceof Error ? e.message : "Could not finish. Try again.";
      // 410: the pick was wrong or the request is gone; the server has already declined it.
      if (e instanceof ApiError && e.status === 410) {
        if (tell) tell("failed", message);
        else phase = "failed";
      }
    } finally {
      busy = false;
    }
  }

  async function decline() {
    const tell = onoutcome;
    busy = true;
    message = "";
    try {
      await api.declineDevice(request.id);
      if (tell) tell("declined", "");
      else onfinish();
    } catch (e) {
      message = e instanceof Error ? e.message : "Could not decline. Try again.";
      if (e instanceof ApiError && e.status === 410) {
        if (tell) tell("failed", message);
        else phase = "failed";
      }
    } finally {
      busy = false;
    }
  }
</script>

<div class={["request", { "in-dialog": inDialog }]}>
  <div class={{ "dialog-body": inDialog }}>
    <DeviceRequestHeading {request} id={headingId} />
    {#if phase === "signedIn"}
      <p class="status" role="status">{message}</p>
    {:else if phase === "failed"}
      <p class="error" role="alert">{message}</p>
    {:else}
      <p class="help" id="{headingId}-help">Pick the code shown on that device.</p>
      <div class="codes">
        <div class="choices" role="group" aria-labelledby="{headingId}-help">
          {#each request.choices as choice (choice)}
            <button class="choice" onclick={() => pick(choice)} disabled={busy}
              >{formatCode(choice)}</button
            >
          {/each}
        </div>
      </div>
      <p class="note">Picking the right code lets that device use this server for 30 days.</p>
      {#if message}<p class="error" role="alert">{message}</p>{/if}
    {/if}
  </div>
  {#if phase !== "signedIn"}
    <div class="dialog-actions">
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
    margin: 16px 0 0;
    line-height: 1.5;
  }
  .request:not(.in-dialog) > .dialog-actions {
    margin-top: 20px;
  }
  .request .help {
    margin-top: 20px;
    color: var(--text);
    font-size: var(--fs-body-app);
    font-weight: 500;
  }
  .request .note {
    margin-top: 12px;
    color: var(--muted);
    font-size: var(--fs-body-sm);
  }
  .status {
    color: var(--good);
  }
  .error {
    color: var(--danger);
  }
  /* All three below each other or all three side by side, so that none looks like the odd one out. */
  .codes {
    container-type: inline-size;
    margin-top: 10px;
  }
  .choices {
    display: grid;
    gap: 8px;
  }
  @container (min-width: 400px) {
    .choices {
      grid-template-columns: repeat(3, 1fr);
    }
  }
  .choice {
    min-height: 60px;
    font-size: var(--fs-title-lg);
    font-weight: 700;
    letter-spacing: 0.06em;
    font-variant-numeric: tabular-nums;
    color: var(--text);
    background: var(--surface-2);
    border: 1px solid var(--line);
    border-radius: var(--radius-control);
    transition: background-color 150ms;
  }
  .choice:hover:not(:disabled) {
    background: var(--surface-3);
  }
  .choice:active:not(:disabled) {
    background: var(--accent-soft);
  }
  .choice:disabled {
    opacity: 0.6;
    cursor: default;
  }
</style>
