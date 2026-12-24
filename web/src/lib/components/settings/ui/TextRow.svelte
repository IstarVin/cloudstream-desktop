<script lang="ts">
  import type { Snippet } from "svelte";
  import type { HTMLInputAttributes } from "svelte/elements";
  import Row from "./Row.svelte";

  // A setting typed in. It commits when you leave the field or press Enter, like the rest of the page.
  let {
    label,
    help,
    value,
    disabled = false,
    stacked = false,
    onchange,
    oninput,
    ...input
  }: {
    label: string;
    help?: string | Snippet;
    value: string;
    disabled?: boolean;
    stacked?: boolean;
    /** Called once, when the edit is finished. */
    onchange?: (value: string) => void;
    /** Called on every keystroke, for a form with its own Save. */
    oninput?: (value: string) => void;
  } & Pick<HTMLInputAttributes, "placeholder" | "maxlength" | "spellcheck" | "class"> = $props();

  const id = $props.id();
  /** What is being typed, until it is committed; then the stored value shows again, even if it didn't change. */
  let typed = $state<string | null>(null);
</script>

<Row
  as="label"
  class="text-row"
  {stacked}
  {label}
  labelId="{id}-label"
  {help}
  helpId="{id}-help"
  {disabled}
>
  <input
    {...input}
    type="text"
    class={[input.class, { stacked }]}
    value={typed ?? value}
    {disabled}
    aria-labelledby="{id}-label"
    aria-describedby={help ? `${id}-help` : undefined}
    oninput={(e) => {
      typed = e.currentTarget.value;
      oninput?.(typed);
    }}
    onchange={() => {
      const text = typed;
      typed = null;
      if (text !== null && text !== value) onchange?.(text);
    }}
    onkeydown={(e) => {
      if (e.key === "Enter") e.currentTarget.blur();
    }}
  />
</Row>

<style>
  input {
    width: min(260px, 45%);
    min-height: 44px;
  }
  input.stacked {
    width: 100%;
  }
  input:disabled {
    color: var(--muted);
    cursor: not-allowed;
  }
  @container (max-width: 480px) {
    :global(.text-row) {
      flex-wrap: wrap;
    }
    :global(.text-row > .copy) {
      flex-basis: 100%;
    }
    input {
      width: 100%;
    }
  }
</style>
