<script lang="ts">
  import { content } from "#lib/nsfw.svelte";
  import { searchState } from "#lib/search-state.svelte";
  import type { Settings } from "#lib/types";
  import { useQueryClient } from "@tanstack/svelte-query";

  let { settings: s, hidden }: { settings: Settings; hidden: boolean } = $props();
  const client = useQueryClient();
</script>

<section {hidden} aria-labelledby="content-heading">
  <div class="section-heading">
    <h2 id="content-heading">Content</h2>
    <p>Choose which providers appear in Cloudstream.</p>
  </div>
  <label class="toggle">
    <span
      ><b>Show NSFW providers</b><small
        >Off hides them from home, search and the plugin list. NSFW content is never added to
        history. Applies to this device only.</small
      ></span
    >
    <input
      type="checkbox"
      role="switch"
      checked={content.showNsfw ?? s.show_nsfw}
      onchange={(e) => {
        content.setShowNsfw(e.currentTarget.checked);
        searchState.reset();
        client.invalidateQueries();
      }}
    />
  </label>
</section>

<style>
  b {
    font-weight: 550;
    font-size: 14px;
  }
  small {
    color: var(--muted);
    font-size: 13px;
  }
  .toggle {
    display: flex;
    min-height: 44px;
    align-items: center;
    justify-content: space-between;
    gap: 16px;
    cursor: pointer;
  }
  .toggle span {
    display: flex;
    gap: 8px;
    align-items: center;
  }
  input[type="checkbox"] {
    appearance: none;
    width: 46px;
    height: 28px;
    border-radius: 999px;
    background: var(--surface-3);
    position: relative;
    flex-shrink: 0;
    cursor: pointer;
    padding: 0;
    border: 1px solid var(--muted);
    transition: background 0.15s;
  }
  input[type="checkbox"]::after {
    content: "";
    position: absolute;
    top: 2px;
    left: 2px;
    width: 22px;
    height: 22px;
    border-radius: 50%;
    background: #fff;
    transition: transform 0.15s;
  }
  input[type="checkbox"]:checked {
    background: var(--accent);
    border-color: var(--accent);
  }
  input[type="checkbox"]:disabled {
    opacity: 0.5;
    cursor: wait;
  }
  input[type="checkbox"]:checked::after {
    transform: translateX(18px);
  }
</style>
