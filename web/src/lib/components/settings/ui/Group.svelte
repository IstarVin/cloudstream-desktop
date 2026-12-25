<script lang="ts">
  import type { Snippet } from "svelte";
  import { groupHeading } from "./heading";

  // Related rows, joined into one block. `note` explains the group; use a row's `help` for a single setting.
  let {
    label,
    count,
    note,
    as = "div",
    children,
  }: {
    label?: string;
    count?: number;
    note?: string | Snippet;
    /** `ul` when the rows are `<li>` items of a list. */
    as?: "div" | "ul";
    children: Snippet;
  } = $props();

  const id = $props.id();
  const heading = groupHeading();
</script>

<section aria-labelledby={label ? `${id}-label` : undefined}>
  {#if label}
    <svelte:element this={heading()} class="label" id="{id}-label"
      >{label}{#if count !== undefined}<span>{count}</span>{/if}</svelte:element
    >
  {/if}
  <svelte:element this={as} class="rows">{@render children()}</svelte:element>
  {#if typeof note === "string"}<p class="note">{note}</p>
  {:else if note}<div class="note">{@render note()}</div>{/if}
</section>

<style>
  section {
    min-width: 0;
  }
  .label {
    margin: 0 0 10px;
    padding-inline: 16px;
    color: var(--muted);
    font-size: var(--fs-body-sm);
    font-weight: 600;
    letter-spacing: 0;
  }
  .label span {
    margin-left: 6px;
    font-weight: 500;
    font-variant-numeric: tabular-nums;
  }
  .rows {
    display: grid;
    /* Not `auto`: a wide control in one row must not push the whole block past the screen. */
    grid-template-columns: minmax(0, 1fr);
    gap: 2px;
    margin: 0;
    padding: 0;
    list-style: none;
    container-type: inline-size;
  }
  .rows > :global(*) {
    border-radius: var(--radius-xs);
  }
  .rows > :global(:first-child) {
    border-start-start-radius: var(--radius);
    border-start-end-radius: var(--radius);
  }
  .rows > :global(:last-child) {
    border-end-start-radius: var(--radius);
    border-end-end-radius: var(--radius);
  }
  .note {
    max-width: 68ch;
    margin: 10px 0 0;
    padding-inline: 16px;
    color: var(--muted);
    font-size: var(--fs-body-sm);
    line-height: 1.55;
  }
</style>
