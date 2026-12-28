<script lang="ts">
  import type { Globe } from "@lucide/svelte";
  import type { Snippet } from "svelte";
  import type { HTMLAttributes } from "svelte/elements";

  // One setting: what it is on the left, its control or value on the right. SwitchRow, SelectRow, TextRow and LinkRow
  // build on it; use it directly for rows with buttons or a plain value.
  let {
    as = "div",
    label,
    labelId,
    help,
    helpId,
    icon: Icon,
    lead,
    tone,
    active = false,
    disabled = false,
    stacked = false,
    compact = false,
    children,
    class: className,
    ...rest
  }: {
    as?: "div" | "label" | "a" | "button" | "li";
    label: string;
    labelId?: string;
    help?: string | Snippet;
    helpId?: string;
    icon?: typeof Globe;
    /** In place of `icon`, for a picture. */
    lead?: Snippet;
    /** `danger` for rows that remove or sign out. */
    tone?: "danger";
    /** The whole row reacts to a click. */
    active?: boolean;
    disabled?: boolean;
    /** The control sits under the text at every width, for ones that need the room. */
    stacked?: boolean;
    /** For long lists of short values. */
    compact?: boolean;
    children?: Snippet;
    href?: string;
    type?: "button";
    target?: string;
    rel?: string;
  } & Omit<HTMLAttributes<HTMLElement>, "children"> = $props();
</script>

<svelte:element
  this={as}
  class={[
    "row",
    tone,
    { active: active && !disabled, iconic: !!(Icon || lead), disabled, stacked, compact },
    className,
  ]}
  disabled={(as === "button" && disabled) || undefined}
  {...rest}
>
  {#if Icon}<span class="row-tile"><Icon size={20} strokeWidth={1.8} aria-hidden="true" /></span
    >{/if}
  {@render lead?.()}
  <span class="copy">
    <span class="label" id={labelId}>{label}</span>
    {#if typeof help === "string"}<span class="help" id={helpId}>{help}</span>
    {:else if help}<span class="help" id={helpId}>{@render help()}</span>{/if}
  </span>
  {@render children?.()}
</svelte:element>

<style>
  .row {
    position: relative;
    display: flex;
    align-items: center;
    gap: 14px;
    width: 100%;
    min-width: 0;
    min-height: 56px;
    padding: 14px 16px;
    /* The card it is in has the fill. */
    background: transparent;
    text-align: left;
    transition: background-color 150ms;
  }
  .active {
    cursor: pointer;
  }
  @media (hover: hover) {
    .active:hover {
      background: var(--row-hover, var(--surface-2));
    }
  }
  .active:active {
    background: var(--surface-3);
  }
  .row:focus-visible {
    z-index: 1;
    outline-offset: -2px;
  }
  /* The hairline above starts past the tile, where the text does. */
  .iconic {
    --inset: 66px;
  }
  .copy {
    display: grid;
    flex: 1;
    gap: 2px;
    min-width: 0;
  }
  .label {
    font-size: var(--fs-body-app);
    font-weight: 500;
    line-height: 20px;
    overflow-wrap: anywhere;
  }
  .help {
    max-width: 62ch;
    color: var(--muted);
    font-size: var(--fs-body);
    line-height: 20px;
    overflow-wrap: anywhere;
  }
  .danger {
    --tone: var(--danger);
  }
  .danger .label {
    color: var(--danger);
  }
  .disabled {
    cursor: not-allowed;
  }
  .disabled .label {
    color: var(--muted);
  }
  .compact {
    padding-block: 6px;
  }
  .stacked {
    flex-wrap: wrap;
  }
  .stacked .copy {
    flex-basis: 100%;
  }
</style>
