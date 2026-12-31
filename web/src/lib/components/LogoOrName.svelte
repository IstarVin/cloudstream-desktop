<script module lang="ts">
  /** How long a logo may take before the name stands in for it. */
  const PATIENCE = 500;
</script>

<script lang="ts">
  /**
   * A title's logo on a hero. Its name stands in for one that is slow to come or doesn't load; a logo mostly follows at
   * once, and the name would only flash before it.
   */
  let {
    name,
    logo,
    heading = false,
  }: {
    name: string;
    logo: string | null;
    /** The name is the page's heading. */
    heading?: boolean;
  } = $props();

  /** Logos that didn't load. */
  let failed = $state<string[]>([]);
  let loaded = $state("");

  const picture = $derived(logo && !failed.includes(logo) ? logo : null);
  // Once the logo is there, the name is left to screen readers.
  const shown = $derived(!!picture && loaded === picture);
  /** The logo that has taken too long. */
  let late = $state("");
  const waiting = $derived(!!picture && !shown && late !== picture);

  $effect(() => {
    const awaited = picture;
    if (!awaited) return;
    const timer = setTimeout(() => (late = awaited), PATIENCE);
    return () => clearTimeout(timer);
  });

  let nameElement = $state<HTMLElement>();
  /** The name doesn't fit its lines. */
  let cut = $state(false);
  /** The name that is shown whole, however many lines it takes. */
  let whole = $state("");
  const open = $derived(whole === name);

  // The page's heading opens on a press where a narrow window cuts it short. While it is open nothing is cut to measure.
  $effect(() => {
    const element = nameElement;
    void name;
    if (!heading || !element || open) return;
    // By a line, not a few pixels: tall letters reach out of a single one.
    const measure = () => (cut = element.scrollHeight > element.clientHeight + 16);
    const resize = new ResizeObserver(measure);
    resize.observe(element);
    // The page's own font can break the lines elsewhere without changing their number.
    void document.fonts.ready.then(measure);
    return () => resize.disconnect();
  });
</script>

<div class="words">
  <svelte:element
    this={heading ? "h1" : "p"}
    bind:this={nameElement}
    class={["name", { "sr-only": shown, waiting, long: name.length > 30, open }]}
    >{name}</svelte:element
  >
  {#if !shown && !waiting && (cut || open)}
    <button
      class="expand"
      aria-label={open ? "Shorten the title" : "Show the whole title"}
      aria-expanded={open}
      onclick={() => (whole = open ? "" : name)}
    ></button>
  {/if}
</div>
{#if picture}
  {#key picture}
    <img
      class={["logo", { loading: !shown }]}
      src={picture}
      alt=""
      draggable="false"
      referrerpolicy="no-referrer"
      onload={() => (loaded = picture)}
      onerror={() => failed.push(picture)}
    />
  {/key}
{/if}

<style>
  .words {
    position: relative;
  }
  /* Over the name rather than around it, so that the heading stays plain text. */
  .expand {
    position: absolute;
    inset: 0;
    border-radius: var(--radius-sm);
  }
  .name {
    margin: 0;
    font-size: 38px;
    font-weight: 700;
    line-height: 42px;
    letter-spacing: -0.01em;
    text-wrap: balance;
    overflow-wrap: anywhere;
  }
  .name.long {
    font-size: 28px;
    line-height: 32px;
  }
  /* Unseen, but still there for screen readers and holding its place. */
  .name.waiting {
    opacity: 0;
  }
  .logo {
    display: block;
    max-width: 60%;
    max-height: 80px;
    margin: 0 auto;
  }
  /* Out of sight and out of the way until it has loaded. */
  .logo.loading {
    position: absolute;
    visibility: hidden;
  }
  @media (max-width: 767px) {
    .name:not(.sr-only, .open) {
      display: -webkit-box;
      -webkit-line-clamp: 3;
      line-clamp: 3;
      -webkit-box-orient: vertical;
      overflow: hidden;
    }
  }
  @media (min-width: 768px) {
    .logo {
      max-width: min(400px, 100%);
      max-height: 120px;
      margin: 0;
    }
  }
  @media (max-height: 479px) {
    .name,
    .name.long {
      font-size: 28px;
      line-height: 32px;
    }
    .logo {
      max-height: 56px;
    }
  }
</style>
