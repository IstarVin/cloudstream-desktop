<script lang="ts">
  import { ChevronRight, ExternalLink, type Globe } from "@lucide/svelte";
  import type { Snippet } from "svelte";
  import Row from "./Row.svelte";

  // A row that opens another page.
  let {
    href,
    label,
    help,
    icon,
    value,
    external = false,
  }: {
    href: string;
    label: string;
    help?: string | Snippet;
    icon?: typeof Globe;
    value?: string;
    external?: boolean;
  } = $props();
</script>

<Row
  as="a"
  active
  {href}
  {label}
  {help}
  {icon}
  target={external ? "_blank" : undefined}
  rel={external ? "noopener noreferrer" : undefined}
>
  <span class="end">
    {#if value}<span>{value}</span>{/if}
    {#if external}<ExternalLink size={17} strokeWidth={1.8} aria-hidden="true" />
    {:else}<ChevronRight size={18} strokeWidth={1.8} aria-hidden="true" />{/if}
  </span>
</Row>

<style>
  .end {
    display: flex;
    align-items: center;
    gap: 8px;
    color: var(--muted);
    font-size: var(--fs-body);
  }
</style>
