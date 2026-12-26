<script lang="ts">
  import { LoaderCircle, Play } from "@lucide/svelte";
  import type { DeviceInfo } from "../lib/types";
  import DeviceIcon from "./DeviceIcon.svelte";

  let {
    devices,
    loading,
    busy,
    rows = false,
    onpick,
  }: {
    devices: DeviceInfo[] | null;
    loading: boolean;
    /** The device being started, shown with a spinner. */
    busy: string | null;
    /** Rows of a card, as in the settings, instead of the items of a menu. */
    rows?: boolean;
    onpick: (device: DeviceInfo) => void;
  } = $props();
</script>

{#if devices === null && loading}
  <p class="note" role="status">
    <LoaderCircle class="spin" size={14} aria-hidden="true" /> Finding players…
  </p>
{:else if !devices?.length}
  <p class="note">No players online. Start mpv on the server or open Cloudstream on a device.</p>
{:else}
  <ul role="list" class={{ rows }}>
    {#each devices as d (d.id)}
      <li>
        <button class="device" disabled={busy !== null} onclick={() => onpick(d)}>
          <span class="icon">
            {#if busy === d.id}
              <LoaderCircle class="spin" size={20} strokeWidth={1.8} aria-hidden="true" />
            {:else}
              <DeviceIcon kind={d.kind} />
            {/if}
          </span>
          <span class="name">{d.name}</span>
          {#if rows}
            <Play size={16} fill="currentColor" strokeWidth={1.8} aria-hidden="true" />
          {/if}
        </button>
      </li>
    {/each}
  </ul>
{/if}

<style>
  ul {
    list-style: none;
    margin: 0;
    padding: 0;
  }
  .device {
    display: flex;
    align-items: center;
    gap: 12px;
    width: 100%;
    min-height: 44px;
    padding: 0 12px;
    border: 0;
    border-radius: var(--radius-item);
    background: transparent;
    color: var(--text);
    font: inherit;
    font-size: var(--fs-body-app);
    font-weight: 500;
    text-align: left;
    cursor: pointer;
  }
  .device:hover:not(:disabled) {
    background: var(--surface-3);
  }
  .device:focus-visible {
    outline: 2px solid var(--accent);
    outline-offset: -2px;
  }
  .device:disabled {
    cursor: default;
    opacity: 0.6;
  }
  .icon {
    display: grid;
    flex: none;
    place-items: center;
  }
  .name {
    flex: 1;
    min-width: 0;
    overflow: hidden;
    text-overflow: ellipsis;
    white-space: nowrap;
  }
  .rows li {
    position: relative;
  }
  /* Starts where the row's text does. */
  .rows li + li::before {
    content: "";
    position: absolute;
    top: 0;
    right: 0;
    left: 66px;
    height: 1px;
    background: var(--hairline);
    pointer-events: none;
  }
  .rows .device {
    gap: 14px;
    min-height: 52px;
    padding: 0 16px;
    border-radius: 0;
  }
  .rows .device:hover:not(:disabled) {
    background: var(--surface-2);
  }
  /* The focus ring follows the card's corners. */
  .rows li:first-child .device {
    border-start-start-radius: var(--radius-card);
    border-start-end-radius: var(--radius-card);
  }
  .rows li:last-child .device {
    border-end-start-radius: var(--radius-card);
    border-end-end-radius: var(--radius-card);
  }
  .rows .icon {
    width: 36px;
    height: 36px;
    border-radius: var(--radius);
    background: color-mix(in srgb, var(--accent) 12%, transparent);
  }
  .rows .device > :global(svg) {
    flex: none;
    color: var(--muted);
  }
  .note {
    display: flex;
    align-items: center;
    gap: 8px;
    margin: 0;
    padding: 12px 16px;
    color: var(--muted);
    font-size: var(--fs-body-sm);
    line-height: 1.5;
  }
  :global(.spin) {
    flex: none;
    animation: spin 0.9s linear infinite;
  }
  @keyframes spin {
    to {
      transform: rotate(360deg);
    }
  }
  @media (prefers-reduced-motion: reduce) {
    :global(.spin) {
      animation: none;
    }
  }
</style>
