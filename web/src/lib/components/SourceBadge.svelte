<script lang="ts">
  import { api } from "#lib/api";
  import { Layers } from "@lucide/svelte";
  import { createQuery } from "@tanstack/svelte-query";

  /** The source a title comes from: its logo and name. */
  let { provider }: { provider: string } = $props();

  const providers = createQuery(() => ({
    queryKey: ["providers"],
    queryFn: api.providers,
    staleTime: 30_000,
  }));
  const icon = $derived(providers.data?.find((p) => p.name === provider)?.iconUrl);
</script>

<span class="source lit-edge">
  <span class="logo" aria-hidden="true">
    <Layers size={13} strokeWidth={1.8} />
    {#if icon}<img
        src={icon}
        alt=""
        referrerpolicy="no-referrer"
        onerror={(e) => e.currentTarget.setAttribute("hidden", "")}
        onload={(e) => e.currentTarget.removeAttribute("hidden")}
      />{/if}
  </span>
  <span class="sr-only">Source: </span>
  <span class="name">{provider}</span>
</span>

<style>
  .source {
    position: relative;
    display: inline-flex;
    align-items: center;
    gap: 8px;
    min-width: 0;
    padding: 4px 12px 4px 4px;
    border-radius: 999px;
    background: rgb(255 255 255 / 0.08);
    font-size: var(--fs-body-sm);
    font-weight: 600;
    line-height: 20px;
  }
  .logo {
    position: relative;
    display: grid;
    place-items: center;
    flex: 0 0 20px;
    height: 20px;
    overflow: hidden;
    border-radius: 50%;
    background: var(--tile);
    color: var(--muted);
  }
  .logo img {
    position: absolute;
    inset: 0;
    width: 100%;
    height: 100%;
    object-fit: contain;
    background: var(--tile);
  }
  .name {
    overflow-wrap: anywhere;
  }
</style>
