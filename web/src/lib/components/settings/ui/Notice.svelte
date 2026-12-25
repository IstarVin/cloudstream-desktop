<script lang="ts">
  import { CircleAlert, Info } from "@lucide/svelte";
  import type { Snippet } from "svelte";

  // Something about this page that needs attention before its settings make sense.
  let {
    tone = "info",
    children,
    action,
  }: { tone?: "info" | "danger"; children: Snippet; action?: Snippet } = $props();
</script>

<div class={["notice", tone]} role={tone === "danger" ? "alert" : "note"}>
  <span class="icon"
    >{#if tone === "danger"}<CircleAlert
        size={20}
        strokeWidth={1.8}
        aria-hidden="true"
      />{:else}<Info size={20} strokeWidth={1.8} aria-hidden="true" />{/if}</span
  >
  <div class="body">{@render children()}</div>
  {@render action?.()}
</div>

<style>
  .notice {
    display: flex;
    flex-wrap: wrap;
    align-items: center;
    gap: 12px 16px;
    padding: 14px 16px;
    border-radius: var(--radius-card);
    background: var(--surface);
    font-size: var(--fs-body);
    line-height: 1.5;
  }
  .icon {
    display: grid;
    flex: none;
    place-items: center;
    width: 24px;
    color: var(--muted);
  }
  .danger {
    background: color-mix(in srgb, var(--danger) 10%, var(--surface));
  }
  .danger .icon {
    color: var(--danger);
  }
  .body {
    flex: 1 1 200px;
    min-width: 0;
    overflow-wrap: anywhere;
  }
  .body :global(p) {
    margin: 0;
  }
  .body :global(p + p) {
    margin-top: 4px;
    color: var(--muted);
    font-size: var(--fs-body-sm);
  }
</style>
