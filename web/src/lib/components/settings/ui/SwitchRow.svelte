<script lang="ts">
  import type { Globe } from "@lucide/svelte";
  import type { Snippet } from "svelte";
  import Row from "./Row.svelte";

  let {
    label,
    help,
    icon,
    checked,
    disabled = false,
    onchange,
  }: {
    label: string;
    help?: string | Snippet;
    icon?: typeof Globe;
    checked: boolean;
    disabled?: boolean;
    onchange: (on: boolean) => void;
  } = $props();

  const id = $props.id();
</script>

<Row as="label" active {label} labelId="{id}-label" {help} helpId="{id}-help" {icon} {disabled}>
  <input
    type="checkbox"
    role="switch"
    {checked}
    {disabled}
    aria-labelledby="{id}-label"
    aria-describedby={help ? `${id}-help` : undefined}
    onchange={(e) => onchange(e.currentTarget.checked)}
  />
</Row>
