<script lang="ts">
  // The placeholder of a `Poster`, built of the same parts so that nothing moves when the title arrives.
  let {
    horizontal = false,
    row = false,
    note = false,
  }: { horizontal?: boolean; row?: boolean; note?: boolean } = $props();
</script>

<div class="tile" class:horizontal class:row>
  <div class="tile-link">
    <div class="tile-art bone"></div>
    <div class="tile-text">
      <div class="tile-name"><span class="bone line title"></span></div>
      <div class="tile-meta"><span class="bone line"></span></div>
      {#if note}<div class="tile-meta note"><span class="bone line"></span></div>{/if}
    </div>
  </div>
</div>

<style>
  /* Each line takes exactly the height of the text it stands for. */
  .line {
    display: block;
    width: 48%;
    height: 10px;
    margin: 4px 0;
    border-radius: var(--radius-xs);
  }
  .line.title {
    width: 80%;
    height: 12px;
  }
</style>
