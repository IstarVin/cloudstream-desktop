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
    return watchPending((list) => (pending = list), 10_000);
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
    class="dialog"
    aria-labelledby="device-request-heading"
    {@attach modal}
    {@attach focusHeading}
    oncancel={finish}
  >
    <div class="dialog-content">
      {#key shown.id}
        <DeviceRequestChoice
          request={shown}
          headingId="device-request-heading"
          onfinish={finish}
          inDialog
        >
          {#snippet extra()}
            <button class="btn" onclick={finish}>Not now</button>
          {/snippet}
        </DeviceRequestChoice>
      {/key}
    </div>
  </dialog>
{/if}
