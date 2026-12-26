<script lang="ts">
  import { ArrowRight, Search, X } from "@lucide/svelte";
  import type { Snippet } from "svelte";
  import type { HTMLFormAttributes } from "svelte/elements";

  let {
    value = $bindable(""),
    label,
    placeholder = label,
    large = false,
    joined = false,
    onsubmit,
    onempty,
    children,
    ...form
  }: {
    value?: string;
    label: string;
    placeholder?: string;
    /** For a page that is about searching, rather than one that also offers it. */
    large?: boolean;
    /** Part of a pill that has its own background and edge. */
    joined?: boolean;
    /** The box was emptied, by typing or with the clear button. */
    onempty?: () => void;
    /** Hidden inputs to send along with the query. */
    children?: Snippet;
  } & Omit<HTMLFormAttributes, "children"> = $props();

  let input: HTMLInputElement;

  function clear() {
    value = "";
    // The button is about to go away; keep the keyboard focus here.
    input.focus();
    onempty?.();
  }
</script>

<form
  {...form}
  class={["search-field", { large, joined }]}
  role="search"
  onsubmit={(e) => {
    // Enter still submits a form whose button isn't there.
    if (value.trim()) onsubmit?.(e);
    else e.preventDefault();
  }}
>
  <Search size={large ? 20 : 18} strokeWidth={1.8} aria-hidden="true" />
  {@render children?.()}
  <input
    bind:this={input}
    type="search"
    name="q"
    aria-label={label}
    {placeholder}
    enterkeyhint="search"
    bind:value
    oninput={() => {
      if (!value) onempty?.();
    }}
  />
  {#if value}
    <button class="clear" type="button" aria-label="Clear search" onclick={clear}
      ><X size={18} strokeWidth={1.8} aria-hidden="true" /></button
    >
  {/if}
  {#if value.trim()}
    <button class="submit" type="submit" aria-label="Submit search"
      ><ArrowRight size={18} strokeWidth={2.2} aria-hidden="true" /></button
    >
  {/if}
</form>

<style>
  .search-field {
    --height: 48px;
    --inset: 5px;
    display: flex;
    align-items: center;
    height: var(--height);
    padding: 0 var(--inset) 0 15px;
    color: var(--muted);
    background: var(--surface-2);
    border: 1px solid var(--line);
    border-radius: var(--radius);
    cursor: text;
    transition:
      background-color 150ms,
      border-color 150ms;
  }
  .search-field.large {
    --height: 56px;
    padding-left: 18px;
  }
  .search-field:hover {
    border-color: rgb(255 255 255 / 0.24);
  }
  /* The ring sits on the field's own edge; the buttons inside keep theirs. */
  .search-field:has(input:focus) {
    border-color: var(--accent);
    outline: 2px solid var(--accent);
    outline-offset: -1px;
  }
  .search-field.joined {
    --height: 40px;
    --inset: 3px;
    padding-left: 12px;
    border-color: transparent;
    border-radius: var(--radius-full);
    background: none;
  }
  .joined:hover {
    background: rgb(255 255 255 / 0.07);
  }
  .search-field.joined:has(input:focus) {
    border-color: var(--accent);
    outline: none;
    background: rgb(255 255 255 / 0.07);
  }
  .joined button {
    border-radius: var(--radius-full);
  }
  .search-field > :global(svg) {
    flex-shrink: 0;
    transition: color 150ms;
  }
  .search-field:has(input:focus) > :global(svg) {
    color: var(--accent);
  }

  input {
    flex: 1;
    min-width: 0;
    height: 100%;
    padding: 0 8px 0 11px;
    border: 0;
    background: none;
    text-overflow: ellipsis;
  }
  .large input {
    padding-left: 13px;
    font-size: var(--fs-body-lg);
  }
  input:focus-visible {
    outline: none;
  }
  input::-webkit-search-cancel-button {
    display: none;
  }

  button {
    display: grid;
    place-items: center;
    flex-shrink: 0;
    width: calc(var(--height) - 2 * var(--inset) - 2px);
    aspect-ratio: 1;
    border-radius: var(--radius-sm);
    transition:
      opacity 150ms,
      transform 200ms cubic-bezier(0.16, 1, 0.3, 1),
      background-color 150ms,
      color 150ms;
    @starting-style {
      opacity: 0;
      transform: scale(0.8);
    }
  }
  .clear:hover {
    color: var(--text);
  }
  .submit {
    color: var(--accent-ink);
    background: var(--accent);
  }
  .submit:hover {
    background: var(--accent-strong);
  }
  .submit:active {
    transform: scale(0.94);
  }
</style>
