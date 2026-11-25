<script lang="ts">
  import SourceProfiles from "#lib/components/SourceProfiles.svelte";
  import type { Settings } from "#lib/types";

  let { settings: s, hidden }: { settings: Settings; hidden: boolean } = $props();
</script>

<section {hidden} aria-labelledby="priority-heading">
  <div class="section-heading">
    <h2 id="priority-heading">Source priority</h2>
    <p>Set which sources and video qualities play first.</p>
  </div>
  <SourceProfiles settings={s} />
</section>
