<script lang="ts">
  /**
   * What has been watched: a filled circle with the check cut out of it. What hasn't has Lucide's plain check.
   * `scripts/generate_lucide.py` draws the same for Android.
   */
  let { size }: { size: number } = $props();
</script>

<svg width={size} height={size} viewBox="0 0 24 24" fill="currentColor" aria-hidden="true">
  <path
    fill-rule="evenodd"
    d="M1.1 12a10.9 10.9 0 1 0 21.8 0a10.9 10.9 0 1 0 -21.8 0zM7.293 12.707L9.793 15.207A1 1 0 0 0 11.207 15.207L16.707 9.707A1 1 0 0 0 15.293 8.293L10.5 13.086L8.707 11.293A1 1 0 0 0 7.293 12.707z"
  />
</svg>

<style>
  svg {
    flex-shrink: 0;
  }
</style>
