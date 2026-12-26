<script lang="ts">
  import type { Snippet } from "svelte";
  import { modal } from "../dialog";

  // The app's ConfirmDialog (web/src/lib/components). Asks before something that can't be undone. Render it while a question is open and drop it from `oncancel`.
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
  class="dialog"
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
  <div class="dialog-content">
    <h2 class="dialog-title" id="{id}-title">{title}</h2>
    <div class="dialog-body" id="{id}-text">{@render children()}</div>
    <div class="dialog-actions">
      <!-- svelte-ignore a11y_autofocus -- the safe choice gets focus when the question opens -->
      <button class="btn" autofocus onclick={oncancel} disabled={busy}>Cancel</button>
      <button class={["btn", { danger, primary: !danger }]} onclick={onconfirm} disabled={busy}
        >{busy && busyLabel ? busyLabel : confirm}</button
      >
    </div>
  </div>
</dialog>
