<script lang="ts">
  import { ChevronLeft, ChevronRight } from "@lucide/svelte";
  import type { ScrollRow } from "../scroll-row.svelte";

  let {
    row,
    name,
    controls,
  }: {
    row: ScrollRow;
    /** What the row holds, for the buttons' names. */
    name: string;
    controls: string;
  } = $props();
</script>

<div class={["arrows", { idle: !row.canBack && !row.canForward }]}>
  <button
    class="shelf-button"
    aria-label={`Scroll ${name} backward`}
    aria-controls={controls}
    disabled={!row.canBack}
    onclick={() => row.step(-1)}><ChevronLeft size={18} aria-hidden="true" /></button
  >
  <button
    class="shelf-button"
    aria-label={`Scroll ${name} forward`}
    aria-controls={controls}
    disabled={!row.canForward}
    onclick={() => row.step(1)}><ChevronRight size={18} aria-hidden="true" /></button
  >
</div>

<style>
  .arrows {
    display: flex;
    align-items: center;
    /* Keeps the touch targets of neighbours apart. */
    gap: 12px;
  }
  /* A row with nowhere to go. The room stays, so that nothing beside them moves once it has more. */
  .idle {
    visibility: hidden;
  }
  @media (max-width: 599px) {
    .arrows {
      display: none;
    }
  }
</style>
