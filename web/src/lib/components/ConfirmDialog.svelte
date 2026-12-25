<script lang="ts">
  import type { Snippet } from "svelte";
  import { modal } from "../dialog";

  // Asks before something that can't be undone. Render it while a question is open and drop it from `oncancel`.
  let {
    title,
    confirm,
    busyLabel,
    busy = false,
    danger = true,
    onconfirm,
    oncancel,
    children,
  }: {
    title: string;
    /** Names the action, such as "Sign out". */
    confirm: string;
    busyLabel?: string;
    busy?: boolean;
    danger?: boolean;
    onconfirm: () => void;
    oncancel: () => void;
    children: Snippet;
  } = $props();

  const id = $props.id();
</script>

<dialog
  {@attach modal}
  aria-labelledby="{id}-title"
  aria-describedby="{id}-text"
  oncancel={(e) => {
    e.preventDefault();
    if (!busy) oncancel();
  }}
  onclick={(e) => {
    // The dialog itself is only hit outside its content: on the backdrop.
    if (e.target === e.currentTarget && !busy) oncancel();
  }}
>
  <div class="content">
    <h2 id="{id}-title">{title}</h2>
    <div class="text" id="{id}-text">{@render children()}</div>
    <div class="actions">
      <!-- svelte-ignore a11y_autofocus -- the safe choice gets focus when the question opens -->
      <button class="btn" autofocus onclick={oncancel} disabled={busy}>Cancel</button>
      <button
        class={["btn", { solid: danger, primary: !danger }]}
        onclick={onconfirm}
        disabled={busy}>{busy && busyLabel ? busyLabel : confirm}</button
      >
    </div>
  </div>
</dialog>

<style>
  dialog {
    width: min(440px, calc(100% - 32px));
    max-width: none;
    padding: 0;
    border: 1px solid var(--line);
    border-radius: var(--radius);
    background: var(--surface);
    color: var(--text);
    box-shadow: 0 20px 60px rgb(0 0 0 / 0.45);
  }
  dialog::backdrop {
    background: var(--overlay);
  }
  .content {
    padding: 24px;
  }
  h2 {
    font-size: var(--fs-title);
  }
  .text {
    margin: 10px 0 24px;
    color: var(--muted);
    font-size: var(--fs-body);
    line-height: 1.55;
    overflow-wrap: anywhere;
  }
  .text :global(p) {
    margin: 0;
  }
  .text :global(p + p) {
    margin-top: 8px;
  }
  .actions {
    display: flex;
    flex-wrap: wrap;
    justify-content: flex-end;
    gap: 10px;
  }
  .solid {
    border-color: transparent;
    background: var(--danger);
    color: var(--accent-ink);
  }
  .solid:hover:not(:disabled) {
    background: color-mix(in srgb, var(--danger) 88%, white);
  }
</style>
