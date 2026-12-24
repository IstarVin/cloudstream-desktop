<script lang="ts">
  import { Ellipsis } from "@lucide/svelte";
  import type { Component } from "svelte";

  // A "…" button with a short list of actions. The popover closes on Escape and outside clicks by itself.
  let {
    label,
    items,
  }: {
    label: string;
    items: {
      label: string;
      icon: Component<{ size?: number; strokeWidth?: number; "aria-hidden"?: "true" }>;
      danger?: boolean;
      disabled?: boolean;
      onclick: () => void;
    }[];
  } = $props();

  const id = $props.id();
  let menu = $state<HTMLElement>();
  let button = $state<HTMLButtonElement>();

  /** Under the button and flush with its right edge; popovers sit in the top layer, so it is placed by hand. */
  function place(open: boolean) {
    if (!open || !menu || !button) return;
    const r = button.getBoundingClientRect();
    const below = r.bottom + 4 + menu.offsetHeight <= window.innerHeight;
    menu.style.right = `${Math.max(8, document.documentElement.clientWidth - r.right)}px`;
    menu.style.top = below ? `${r.bottom + 4}px` : "auto";
    menu.style.bottom = below ? "auto" : `${window.innerHeight - r.top + 4}px`;
  }

  function onfocusout(e: FocusEvent) {
    const to = e.relatedTarget as Node | null;
    if (to && to !== button && !menu?.contains(to)) menu?.hidePopover();
  }
</script>

<svelte:window onscroll={() => menu?.hidePopover()} onresize={() => menu?.hidePopover()} />

<button
  bind:this={button}
  class="btn trigger"
  popovertarget="{id}-menu"
  aria-label={label}
  title={label}><Ellipsis size={20} strokeWidth={1.8} aria-hidden="true" /></button
>
<div
  bind:this={menu}
  id="{id}-menu"
  class="menu"
  popover="auto"
  ontoggle={(e) => place(e.newState === "open")}
  {onfocusout}
>
  {#each items as item, i (item.label)}
    <!-- svelte-ignore a11y_autofocus -- opening the menu moves to its first action -->
    <button
      class={{ danger: item.danger }}
      autofocus={i === 0}
      disabled={item.disabled}
      onclick={() => {
        menu?.hidePopover();
        item.onclick();
      }}><item.icon size={18} strokeWidth={1.8} aria-hidden="true" /> {item.label}</button
    >
  {/each}
</div>

<style>
  .trigger {
    width: 44px;
    padding: 0;
  }
  .menu {
    position: fixed;
    inset: auto;
    min-width: 200px;
    margin: 0;
    padding: 6px;
    border: 1px solid var(--line);
    border-radius: var(--radius);
    background: var(--surface-2);
    color: var(--text);
    box-shadow: 0 12px 40px rgb(0 0 0 / 0.5);
  }
  .menu button {
    display: flex;
    align-items: center;
    gap: 12px;
    width: 100%;
    min-height: 44px;
    padding: 0 10px;
    border-radius: var(--radius-sm);
    text-align: left;
    font-weight: 500;
  }
  .menu button:hover:not(:disabled) {
    background: var(--surface-3);
  }
  .menu button:focus-visible {
    outline-offset: -2px;
  }
  .menu button:disabled {
    opacity: 0.45;
    cursor: default;
  }
  .menu .danger {
    color: var(--danger);
  }
</style>
