<script lang="ts">
  import { CircleAlert, RefreshCw } from "@lucide/svelte";

  // Something from a source or the server didn't load: plain words first, its own message tucked away.
  let {
    title,
    message,
    block = false,
    onretry,
    onchange,
  }: {
    title: string;
    message?: string | null;
    /** Stands in for a whole page or list, rather than one row of it. */
    block?: boolean;
    onretry: () => void;
    /** Offers another source. */
    onchange?: () => void;
  } = $props();
</script>

<div class={["load-error", { block }]} role={block ? "alert" : "status"}>
  {#if block}
    <CircleAlert size={32} strokeWidth={1.8} aria-hidden="true" />
    <h2>{title}</h2>
  {:else}
    <p class="title">{title}</p>
  {/if}
  <div class="actions">
    <button class="btn" onclick={onretry}
      ><RefreshCw size={16} strokeWidth={1.8} aria-hidden="true" /> Try again</button
    >
    {#if onchange}<button class="btn" onclick={onchange}>Change source</button>{/if}
  </div>
  {#if message}
    <details>
      <summary>Details</summary>
      <p>{message}</p>
    </details>
  {/if}
</div>

<style>
  .load-error {
    display: flex;
    flex-wrap: wrap;
    align-items: center;
    gap: 4px 16px;
    padding: 16px 20px;
    background: var(--surface);
    border-radius: var(--radius);
    min-width: 0;
  }
  .title {
    flex: 1 1 180px;
    margin: 0;
    color: var(--muted);
  }
  .actions {
    display: flex;
    flex-wrap: wrap;
    justify-content: center;
    gap: 10px;
  }
  details {
    flex-basis: 100%;
    min-width: 0;
    color: var(--muted);
    font-size: var(--fs-body-sm);
  }
  summary {
    width: fit-content;
    min-height: 44px;
    padding-block: 12px;
    cursor: pointer;
  }
  details p {
    margin: 0;
    max-height: 200px;
    overflow: auto;
    white-space: pre-wrap;
    overflow-wrap: anywhere;
  }
  .block {
    flex-direction: column;
    gap: 16px;
    max-width: 480px;
    margin: 32px auto 0;
    padding: 32px 16px 16px;
    background: none;
    color: var(--muted);
    text-align: center;
  }
  h2 {
    color: var(--text);
    font-size: var(--fs-title);
    overflow-wrap: anywhere;
  }
  .block details {
    flex-basis: auto;
    align-self: stretch;
  }
  .block summary {
    margin-inline: auto;
  }
  .block details p {
    text-align: left;
  }
</style>
