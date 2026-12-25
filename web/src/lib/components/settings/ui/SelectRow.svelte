<script lang="ts" generics="T extends string | number">
  import { ChevronDown } from "@lucide/svelte";
  import type { Snippet } from "svelte";
  import Row from "./Row.svelte";

  let {
    label,
    help,
    value,
    options,
    disabled = false,
    onchange,
  }: {
    label: string;
    help?: string | Snippet;
    value: T;
    options: { value: T; label: string; disabled?: boolean }[];
    disabled?: boolean;
    onchange: (value: T) => void;
  } = $props();

  const id = $props.id();
  const shown = $derived(options.find((o) => o.value === value)?.label ?? String(value));
</script>

<Row
  as="label"
  active
  class="select-row"
  {label}
  labelId="{id}-label"
  {help}
  helpId="{id}-help"
  {disabled}
>
  <span class="value" aria-hidden="true"
    ><span>{shown}</span><ChevronDown size={16} strokeWidth={2} /></span
  >
  <!-- The select covers the row, so all of it opens the browser's own picker; the value above is what people see. -->
  <select
    class="row-select"
    value={String(value)}
    {disabled}
    aria-labelledby="{id}-label"
    aria-describedby={help ? `${id}-help` : undefined}
    onchange={(e) => {
      const picked = options.find((o) => String(o.value) === e.currentTarget.value);
      if (picked) onchange(picked.value);
    }}
  >
    {#each options as o (o.value)}<option value={String(o.value)} disabled={o.disabled}
        >{o.label}</option
      >{/each}
  </select>
</Row>

<style>
  .value {
    display: flex;
    align-items: center;
    justify-content: flex-end;
    gap: 6px;
    max-width: 50%;
    color: var(--muted);
    font-size: var(--fs-body);
    line-height: 1.35;
    text-align: right;
  }
  .value span {
    color: var(--text);
    overflow-wrap: anywhere;
  }
  select {
    position: absolute;
    inset: 0;
    width: 100%;
    height: 100%;
    min-height: 0;
    border-radius: inherit;
  }
  /* A select that can't be used is dimmed everywhere else, which would show this one on top of the row. */
  select,
  select:disabled {
    opacity: 0;
  }
  :global(.select-row:has(select:focus-visible)) {
    z-index: 1;
    outline: 2px solid var(--accent);
    outline-offset: -2px;
  }
  :global(.select-row.disabled) .value span {
    color: var(--muted);
  }
</style>
