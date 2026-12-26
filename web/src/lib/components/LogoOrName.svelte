<script lang="ts">
  /** A title's logo on a hero. Its name stands in until the logo is there, and for one that doesn't load. */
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
  // The name stays until the logo is there, and is then left to screen readers.
  const shown = $derived(!!picture && loaded === picture);
</script>

<svelte:element
  this={heading ? "h1" : "p"}
  class={["name", { "sr-only": shown, long: name.length > 30 }]}>{name}</svelte:element
>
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
    .name:not(.sr-only) {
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
