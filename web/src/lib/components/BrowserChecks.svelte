<script lang="ts">
  import { api } from "#lib/api";
  import { toasts } from "#lib/toast.svelte";
  import type { BrowserCheck } from "#lib/types";
  import { TriangleAlert, X } from "@lucide/svelte";
  import { createQuery, useQueryClient } from "@tanstack/svelte-query";

  // Checks the background browser couldn't pass (usually Turnstile). Solving opens a Chromium window on the
  // desktop; the request that hit the check waits for it, and later ones reuse the cookies.
  const client = useQueryClient();
  const browser = createQuery(() => ({
    queryKey: ["browser"],
    queryFn: api.browser,
    refetchInterval: (q) => (q.state.data?.checks.some((c) => c.solving) ? 1500 : 10_000),
  }));

  async function act(fn: () => Promise<unknown>) {
    try {
      client.setQueryData(["browser"], await fn());
    } catch (e) {
      toasts.error(e);
    }
  }

  const what = (c: BrowserCheck) =>
    c.kind === "cloudflare"
      ? "Cloudflare is asking for a human check"
      : "This page didn't finish loading in the background browser";
</script>

{#if browser.data?.checks.length}
  <div class="checks">
    {#each browser.data.checks as c (c.id)}
      <div class="check" role="status">
        <span class="icon"><TriangleAlert size={18} strokeWidth={1.8} aria-hidden="true" /></span>
        <div class="text">
          <b>{c.host}</b>
          <small>
            {#if c.solving}
              Pass the check in the Chromium window on the server's screen{c.kind === "page"
                ? ", then close the tab"
                : ""}.
            {:else}
              {what(c)}. Solving opens it in a window on the server's screen.
            {/if}
          </small>
        </div>
        {#if c.solving}
          <span class="spinner" aria-label="Waiting"></span>
        {:else}
          <button class="btn primary" onclick={() => act(() => api.solveCheck(c.id))}>Solve</button>
        {/if}
        <button
          class="dismiss"
          onclick={() => act(() => api.dismissCheck(c.id))}
          aria-label="Dismiss"><X size={18} strokeWidth={1.8} aria-hidden="true" /></button
        >
      </div>
    {/each}
  </div>
{/if}

<style>
  .checks {
    max-width: 1400px;
    margin: 0 auto;
    padding: calc(var(--nav-top) + 12px) 16px 0;
    display: flex;
    flex-direction: column;
    gap: 8px;
  }
  /* The cast button floats over the top right corner. */
  :global(.cast-top) ~ .checks {
    padding-right: 64px;
  }
  /* They stand under the navigation, so the page after them doesn't have to. A settings page's heading still does, once stuck. */
  .checks ~ :global(.page:not(.opened)) {
    --nav-top: 0px;
  }
  .check {
    display: flex;
    align-items: center;
    gap: 12px;
    padding: 10px 12px;
    border-radius: var(--radius);
    background: var(--accent-soft);
    border: 1px solid color-mix(in srgb, var(--accent) 35%, transparent);
  }
  .icon {
    color: var(--warning);
    display: grid;
  }
  .text {
    flex: 1;
    min-width: 0;
    display: flex;
    flex-direction: column;
  }
  .text b {
    overflow: hidden;
    text-overflow: ellipsis;
    white-space: nowrap;
  }
  small {
    color: var(--muted);
    font-size: var(--fs-body-sm);
  }
  .btn {
    flex-shrink: 0;
  }
  .dismiss {
    color: var(--faint);
    display: grid;
    padding: 4px;
  }
  .dismiss:hover {
    color: var(--text);
  }
</style>
