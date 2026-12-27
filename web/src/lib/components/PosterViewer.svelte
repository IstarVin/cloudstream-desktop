<script lang="ts">
  import { X } from "@lucide/svelte";
  import { modal } from "../dialog";

  // The poster over the whole window. Render it while it is open and drop it from `onclose`.
  let { src, name, onclose }: { src: string; name: string; onclose: () => void } = $props();
</script>

<!-- A click anywhere closes it, the picture included. Escape does too. -->
<!-- svelte-ignore a11y_click_events_have_key_events -->
<dialog
  class="viewer"
  {@attach modal}
  aria-label="Poster of {name}"
  oncancel={(e) => {
    e.preventDefault();
    onclose();
  }}
  onclick={onclose}
>
  <img {src} alt="" referrerpolicy="no-referrer" />
  <button class="close" aria-label="Close"
    ><X size={22} strokeWidth={1.8} aria-hidden="true" /></button
  >
</dialog>

<style>
  .viewer {
    width: 100%;
    max-width: none;
    height: 100%;
    max-height: none;
    padding: 24px 24px 88px;
    border: 0;
    background: rgb(0 0 0 / 0.85);
    -webkit-backdrop-filter: blur(24px);
    backdrop-filter: blur(24px);
    cursor: zoom-out;
  }
  .viewer::backdrop {
    background: transparent;
  }
  img {
    display: block;
    width: 100%;
    height: 100%;
    object-fit: contain;
  }
  .close {
    position: absolute;
    bottom: calc(20px + var(--safe-b));
    left: 20px;
    display: grid;
    place-items: center;
    width: 48px;
    height: 48px;
    border: 0;
    border-radius: 50%;
    background: var(--surface-3);
    color: var(--on-image);
  }
  @media (prefers-reduced-motion: no-preference) {
    .viewer[open] {
      animation: fade-in 200ms ease-out both;
    }
  }
</style>
