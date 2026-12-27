<script lang="ts">
  import { CircleAlert, House, RefreshCw, SearchX } from "@lucide/svelte";
  import { page } from "$app/state";

  const missing = $derived(page.status === 404);
  const title = $derived(missing ? "Page not found" : "Something went wrong");
</script>

<svelte:head><title>{title} · Cloudstream</title></svelte:head>

<div class="page">
  <div class="empty error-page">
    {#if missing}
      <SearchX size={32} strokeWidth={1.8} aria-hidden="true" />
    {:else}
      <CircleAlert size={32} strokeWidth={1.8} aria-hidden="true" />
    {/if}
    <h1>{title}</h1>
    <p>
      {missing
        ? "There is nothing at this address. The link may be old or mistyped."
        : "This page didn't load."}
    </p>
    <div class="actions">
      {#if !missing}
        <button class="btn" onclick={() => location.reload()}
          ><RefreshCw size={16} strokeWidth={1.8} aria-hidden="true" /> Try again</button
        >
      {/if}
      <a class="btn primary" href="/"
        ><House size={16} strokeWidth={1.8} aria-hidden="true" /> Go to Home</a
      >
    </div>
    {#if !missing && page.error?.message}
      <details>
        <summary>Details</summary>
        <p>{page.error.message}</p>
      </details>
    {/if}
  </div>
</div>

<style>
  .error-page {
    display: flex;
    flex-direction: column;
    align-items: center;
    justify-content: center;
    gap: 12px;
    min-height: 60dvh;
  }
  h1 {
    color: var(--text);
    font-size: var(--fs-title-lg);
  }
  p {
    margin: 0;
    max-width: 420px;
  }
  .actions {
    display: flex;
    flex-wrap: wrap;
    justify-content: center;
    gap: 10px;
    margin-top: 8px;
  }
  details {
    max-width: 100%;
    font-size: var(--fs-body-sm);
  }
  summary {
    min-height: 44px;
    padding-block: 12px;
    cursor: pointer;
  }
  details p {
    overflow-wrap: anywhere;
  }
</style>
