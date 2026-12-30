<script lang="ts">
  import { tick } from "svelte";

  // A device code in six cells, grouped like the code on the other screen. One real input lies over the cells, so
  // pasting, on-screen keyboards and screen readers work as in any text field.
  let {
    value = $bindable(""),
    id,
    describedby,
    invalid = false,
    readonly = false,
    autofocus = false,
    oncomplete,
  }: {
    /** As typed, without spaces and dashes; the case is only changed for the eye. */
    value?: string;
    id: string;
    describedby?: string;
    invalid?: boolean;
    readonly?: boolean;
    /** Only where that doesn't open an on-screen keyboard. */
    autofocus?: boolean;
    /** The sixth character is there. */
    oncomplete?: () => void;
  } = $props();

  const LENGTH = 6;
  let input: HTMLInputElement;
  let focused = $state(false);
  /** Everything is selected, so the next character replaces it. */
  let all = $state(false);

  function change(raw: string) {
    const next = raw.replace(/[^a-z0-9]/gi, "").slice(0, LENGTH);
    const complete = next.length === LENGTH && next !== value;
    value = next;
    if (complete) oncomplete?.();
  }

  /** The cells show the cursor after the last character, so it has to be there. */
  function keepAtEnd() {
    const end = input.value.length;
    all = end > 0 && input.selectionStart === 0 && input.selectionEnd === end;
    if (!all && input.selectionStart !== end) input.setSelectionRange(end, end);
  }

  function onkeydown(e: KeyboardEvent) {
    if (["ArrowLeft", "ArrowUp", "Home"].includes(e.key)) e.preventDefault();
  }

  /** Ready to type: what is there from an earlier try gets replaced. */
  export async function focus() {
    await tick();
    input.focus({ preventScroll: true });
    input.select();
    keepAtEnd();
  }
</script>

<div class={["field", { invalid, readonly }]}>
  <div class="cells" aria-hidden="true">
    {#each { length: LENGTH } as _, i (i)}
      <span
        class={[
          "cell",
          {
            current: focused && !readonly && i === Math.min(value.length, LENGTH - 1),
            caret: focused && !readonly && !all && i === value.length,
            picked: focused && all && i < value.length,
          },
        ]}>{value[i] ?? ""}</span
      >
    {/each}
  </div>
  <input
    bind:this={input}
    bind:value={() => value, change}
    {id}
    {readonly}
    aria-describedby={describedby}
    aria-invalid={invalid}
    autocomplete="off"
    autocapitalize="characters"
    autocorrect="off"
    spellcheck="false"
    enterkeyhint="go"
    {onkeydown}
    onkeyup={keepAtEnd}
    onpointerup={keepAtEnd}
    onselect={keepAtEnd}
    oninput={keepAtEnd}
    onfocus={() => {
      focused = true;
      keepAtEnd();
    }}
    onblur={() => (focused = false)}
    {@attach (el) => {
      if (autofocus && matchMedia("(hover: hover) and (pointer: fine)").matches)
        el.focus({ preventScroll: true });
    }}
  />
</div>

<style>
  .field {
    position: relative;
  }
  .cells {
    display: grid;
    /* Two groups of three, as the code is written on the device. */
    grid-template-columns: repeat(3, minmax(0, 1fr)) 2px repeat(3, minmax(0, 1fr));
    gap: 6px;
  }
  .cell {
    display: grid;
    place-items: center;
    height: 60px;
    border: 1px solid var(--line);
    border-radius: var(--radius-control);
    background: var(--surface-2);
    font-size: var(--fs-headline);
    font-weight: 700;
    font-variant-numeric: tabular-nums;
    line-height: 1;
    text-transform: uppercase;
    transition:
      border-color 150ms,
      background-color 150ms;
  }
  .cell:nth-child(4) {
    grid-column: 5;
  }
  .field:not(.readonly):hover .cell {
    border-color: rgb(255 255 255 / 0.24);
  }
  .invalid .cell,
  .field.invalid:hover .cell {
    border-color: var(--danger);
  }
  .field .current {
    border-color: var(--accent);
    box-shadow: inset 0 0 0 1px var(--accent);
  }
  .picked {
    background: var(--accent-soft);
  }
  .caret::after {
    content: "";
    width: 2px;
    height: 26px;
    border-radius: 1px;
    background: var(--accent);
    animation: blink 1.1s step-end infinite;
  }
  .readonly .cell {
    color: var(--muted);
  }
  @keyframes blink {
    50% {
      opacity: 0;
    }
  }
  /* The cells draw the text, the cursor and the focus. */
  input,
  input:hover,
  input:focus-visible {
    position: absolute;
    inset: 0;
    width: 100%;
    height: 100%;
    padding: 0;
    border: 0;
    outline: none;
    background: transparent;
    color: transparent;
    caret-color: transparent;
    font-size: var(--fs-title);
  }
  input::selection {
    background: transparent;
    color: transparent;
  }
  @media (prefers-reduced-motion: reduce) {
    .caret::after {
      animation: none;
    }
  }
</style>
