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
    // In a window with room neither below nor above, over the button rather than off the screen.
    menu.style.top = `${below ? r.bottom + 4 : Math.max(8, r.top - 4 - menu.offsetHeight)}px`;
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
  class="menu popup floating"
  popover="auto"
  ontoggle={(e) => place(e.newState === "open")}
  {onfocusout}
>
  {#each items as item, i (item.label)}
    <!-- svelte-ignore a11y_autofocus -- opening the menu moves to its first action -->
    <button
      class={["popup-item", { danger: item.danger }]}
      autofocus={i === 0}
      disabled={item.disabled}
      onclick={() => {
        menu?.hidePopover();
        item.onclick();
      }}><item.icon size={20} strokeWidth={1.8} aria-hidden="true" /> {item.label}</button
    >
  {/each}
</div>

<style>
  .trigger {
    width: 44px;
    padding: 0;
  }
  .menu {
    max-height: calc(100dvh - 16px);
    overflow-y: auto;
  }
  .menu button:focus-visible {
    outline-offset: -2px;
  }
  .menu button:disabled {
    cursor: default;
  }
  .menu .danger {
    color: var(--danger);
  }
</style>
