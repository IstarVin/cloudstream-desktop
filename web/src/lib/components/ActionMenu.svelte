<script lang="ts">
  import { Ellipsis } from "@lucide/svelte";
  import type { Component, Snippet } from "svelte";

  // A "…" button with a short list of actions. The popover closes on Escape and outside clicks by itself.
  let {
    label,
    items,
    quiet = false,
    trigger,
  }: {
    label: string;
    /** A button of the caller's own in place of "…"; it takes the menu's id as its `popovertarget`. */
    trigger?: Snippet<[string]>;
    /** Without a frame, for a button inside a row or beside a heading. */
    quiet?: boolean;
    items: ({
      label: string;
      icon: Component<{ size?: number; strokeWidth?: number; "aria-hidden"?: "true" }>;
      danger?: boolean;
      disabled?: boolean;
      /** `file` is the address of a file to save. */
    } & ({ onclick: () => void; file?: undefined } | { file: string; onclick?: undefined }))[];
  } = $props();

  const id = $props.id();
  let menu = $state<HTMLElement>();
  const opener = () => document.querySelector<HTMLElement>(`[popovertarget="${id}-menu"]`);

  /** Under the button and flush with its right edge; popovers sit in the top layer, so it is placed by hand. */
  function place(open: boolean) {
    const button = opener();
    if (!open || !menu || !button) return;
    const r = button.getBoundingClientRect();
    const below = r.bottom + 4 + menu.offsetHeight <= window.innerHeight;
    menu.style.right = `${Math.max(8, document.documentElement.clientWidth - r.right)}px`;
    // In a window with room neither below nor above, over the button rather than off the screen.
    menu.style.top = `${below ? r.bottom + 4 : Math.max(8, r.top - 4 - menu.offsetHeight)}px`;
  }

  function onfocusout(e: FocusEvent) {
    const to = e.relatedTarget as Node | null;
    if (to && to !== opener() && !menu?.contains(to)) menu?.hidePopover();
  }
</script>

<svelte:window onscroll={() => menu?.hidePopover()} onresize={() => menu?.hidePopover()} />

{#if trigger}
  {@render trigger(`${id}-menu`)}
{:else}
  <button
    class={["trigger", { btn: !quiet, quiet }]}
    popovertarget="{id}-menu"
    aria-label={label}
    title={label}><Ellipsis size={20} strokeWidth={1.8} aria-hidden="true" /></button
  >
{/if}
<div
  bind:this={menu}
  id="{id}-menu"
  class="menu popup floating"
  popover="auto"
  ontoggle={(e) => place(e.newState === "open")}
  {onfocusout}
>
  {#each items as item, i (item.label)}
    {#if item.file != null}
      <!-- svelte-ignore a11y_autofocus -- opening the menu moves to its first action -->
      <a
        class="popup-item"
        autofocus={i === 0}
        href={item.file}
        download
        data-sveltekit-reload
        onclick={() => menu?.hidePopover()}
        ><item.icon size={20} strokeWidth={1.8} aria-hidden="true" /> {item.label}</a
      >
    {:else}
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
    {/if}
  {/each}
</div>

<style>
  .trigger {
    width: 44px;
    padding: 0;
  }
  .quiet {
    display: grid;
    place-items: center;
    height: 44px;
    border-radius: var(--radius-control);
    color: var(--muted);
  }
  .quiet:hover {
    background: var(--surface-2);
    color: var(--text);
  }
  .menu {
    max-height: calc(100dvh - 16px);
    overflow-y: auto;
  }
  .popup-item:focus-visible {
    outline-offset: -2px;
  }
  .menu button:disabled {
    cursor: default;
  }
  .menu .danger {
    color: var(--danger);
  }
</style>
