<script lang="ts">
  import { page } from "$app/state";
  import { untrack } from "svelte";
  import type { PendingDevice } from "../api";
  import { modal } from "../dialog";
  import { nextRequest, watchPending } from "../device-requests";
  import DeviceRequestChoice from "./DeviceRequestChoice.svelte";

  let pending = $state<PendingDevice[]>([]);
  /** Dismissed with "Not now" (or settled) in this tab only. */
  let dismissed = $state<ReadonlySet<string>>(new Set());
  /** The request on screen; held so it doesn't vanish mid-decision when a poll no longer lists it. */
  let shown = $state<PendingDevice | null>(null);

  // /activate lists the requests itself.
  const onActivate = $derived(page.url.pathname.startsWith("/activate"));

  $effect(() => {
    if (onActivate) {
      // /activate decides requests itself; drop the held one so it can't re-pop stale afterwards.
      untrack(() => (shown = null));
      return;
    }
    return watchPending((list) => (pending = list));
  });

  $effect(() => {
    const next = nextRequest(pending, dismissed);
    if (!onActivate && !untrack(() => shown) && next) shown = next;
  });

  /** Start on the description, not a code button, so a stray Enter can't pick a code. */
  function focusHeading(dialog: HTMLDialogElement) {
    dialog.querySelector<HTMLElement>("#device-request-heading")?.focus({ preventScroll: true });
  }

  function finish() {
    if (shown) dismissed = new Set([...dismissed, shown.id]);
    shown = null;
  }
</script>

{#if shown && !onActivate}
  <dialog
    class="prompt"
    aria-labelledby="device-request-heading"
    {@attach modal}
    {@attach focusHeading}
    oncancel={finish}
  >
    {#key shown.id}
      <DeviceRequestChoice request={shown} headingId="device-request-heading" onfinish={finish}>
        {#snippet extra()}
          <button class="btn" onclick={finish}>Not now</button>
        {/snippet}
      </DeviceRequestChoice>
    {/key}
  </dialog>
{/if}

<style>
  .prompt {
    width: min(440px, calc(100% - 32px));
    max-height: 86dvh;
    padding: 24px;
    color: var(--text);
    background: var(--surface);
    border: 1px solid var(--line);
    border-radius: var(--radius-lg);
    z-index: 70;
  }
  .prompt::backdrop {
    background: var(--overlay);
  }
  @media (prefers-reduced-motion: no-preference) {
    .prompt {
      animation: pop 200ms cubic-bezier(0.16, 1, 0.3, 1) both;
    }
    .prompt::backdrop {
      animation: scrim-in 200ms ease-out both;
    }
  }
  @keyframes pop {
    from {
      transform: translateY(12px);
      opacity: 0;
    }
  }
  @keyframes scrim-in {
    from {
      opacity: 0;
    }
  }
</style>
