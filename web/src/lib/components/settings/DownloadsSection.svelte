<script lang="ts">
  import type { DownloadTools, Settings } from "#lib/types";

  let {
    settings: s,
    hidden,
    save,
    tools,
  }: {
    settings: Settings;
    hidden: boolean;
    save: (patch: Partial<Settings>) => Promise<void>;
    tools: DownloadTools | undefined;
  } = $props();

  /** The choices, plus the stored value when it isn't one of them, so the select never shows a value that isn't set. */
  const withCurrent = (choices: number[], current: number) =>
    choices.includes(current) ? choices : [...choices, current].sort((a, b) => a - b);
  const concurrentChoices = $derived(withCurrent([1, 2, 3, 4, 5], s.download_concurrent));
  const connectionChoices = $derived(
    withCurrent(
      Array.from({ length: 16 }, (_, i) => i + 1),
      s.download_connections,
    ),
  );
  const profileMissing = $derived(
    !s.source_profiles.some((profile) => profile.id === s.download_source_profile),
  );

  const missing = $derived(
    tools ? [!tools.ytDlp && "yt-dlp", !tools.aria2c && "aria2c"].filter(Boolean) : [],
  );
</script>

<section {hidden} aria-labelledby="downloads-heading">
  <div class="section-heading">
    <h2 id="downloads-heading">Downloads</h2>
    <p>Episodes and movies download on the server: yt-dlp for HLS streams, aria2c for files.</p>
  </div>

  {#if tools}
    <p class={["tools", { bad: !tools.enabled || missing.length }]} role="status">
      {#if !tools.enabled}
        Downloads are turned off in the server's config.toml (<code>downloads.enabled</code>).
      {:else if missing.length}
        Install {missing.join(" and ")} on the server to download.
      {:else}
        yt-dlp {tools.ytDlp} · aria2c {tools.aria2c} · {tools.ffmpeg
          ? `ffmpeg ${tools.ffmpeg}`
          : "no ffmpeg (HLS won't be remuxed to .mkv)"}
      {/if}
    </p>
  {/if}

  <h3>Links</h3>
  <label class="setting-row">
    <span class="setting-copy"
      ><b>Download profile</b>
      <small class="muted"
        >The source profile that ranks links for downloads, like Cloudstream's Download profile.
        Edit profiles under Source priority.</small
      ></span
    >
    <select
      value={s.download_source_profile}
      onchange={(e) => save({ download_source_profile: Number(e.currentTarget.value) })}
    >
      {#each s.source_profiles as profile (profile.id)}
        <option value={profile.id}>{profile.name}</option>
      {/each}
      {#if profileMissing}
        <option value={s.download_source_profile}
          >Unknown profile ({s.download_source_profile})</option
        >
      {/if}
    </select>
  </label>
  <label class="toggle">
    <span class="stack"
      ><b>Save subtitles</b><small
        >Up to three subtitles in your language, saved next to the video.</small
      ></span
    >
    <input
      type="checkbox"
      role="switch"
      checked={s.download_subtitles}
      onchange={(e) => save({ download_subtitles: e.currentTarget.checked })}
    />
  </label>

  <h3>Speed</h3>
  <label class="setting-row">
    <span class="setting-copy"
      ><b>Downloads at once</b>
      <small class="muted">The rest wait in the queue.</small></span
    >
    <select
      value={s.download_concurrent}
      onchange={(e) => save({ download_concurrent: Number(e.currentTarget.value) })}
    >
      {#each concurrentChoices as n (n)}<option value={n}>{n}</option>{/each}
    </select>
  </label>
  <label class="setting-row">
    <span class="setting-copy"
      ><b>Connections per download</b>
      <small class="muted">More can be faster, but some hosts block clients that open many.</small
      ></span
    >
    <select
      value={s.download_connections}
      onchange={(e) => save({ download_connections: Number(e.currentTarget.value) })}
    >
      {#each connectionChoices as n (n)}<option value={n}>{n}</option>{/each}
    </select>
  </label>
</section>

<style>
  /* The same rows as the other settings sections (PlaybackSection). */
  h3 {
    font-size: 13px;
    font-weight: 600;
    color: var(--muted);
    margin-top: 12px;
  }
  .setting-row {
    display: grid;
    grid-template-columns: minmax(0, 1fr) minmax(190px, 230px);
    align-items: center;
    gap: 24px;
  }
  .setting-copy,
  .stack {
    display: grid;
    gap: 5px;
  }
  .setting-row select {
    width: 100%;
  }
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
  input[type="checkbox"]:checked::after {
    transform: translateX(18px);
  }
  code {
    font-size: 12.5px;
  }
  @media (max-width: 1199px) {
    .setting-row {
      grid-template-columns: minmax(0, 1fr);
      gap: 12px;
    }
  }
  .tools {
    margin: 0 0 8px;
    padding: 10px 14px;
    border-radius: var(--radius-sm);
    background: var(--surface-2);
    color: var(--muted);
    font-size: 13px;
  }
  .tools.bad {
    color: var(--danger);
  }
</style>
