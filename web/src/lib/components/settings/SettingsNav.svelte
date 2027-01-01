<script lang="ts">
  import { api } from "#lib/api";
  import { cast } from "#lib/cast.svelte";
  import { LOCAL_KEY } from "#lib/local";
  import { prefs } from "#lib/player/prefs.svelte";
  import { sourceProfileChanges } from "#lib/settings/profile";
  import {
    SETTINGS_PAGES,
    settingsHref,
    type SettingsPageId,
    type SettingsScope,
  } from "#lib/settings/pages";
  import { profileDraft, useSettings } from "#lib/settings/store.svelte";
  import {
    autoplaySummary,
    browserSummary,
    desktopPlayerSummary,
    devicesSummary,
    downloadsSummary,
    generalSummary,
    localSummary,
    playerSummary,
    pluginsSummary,
    prioritySummary,
    subtitleSummary,
    syncSummary,
    type Summary,
  } from "#lib/settings/summary";
  import { ChevronRight } from "@lucide/svelte";
  import { createQuery } from "@tanstack/svelte-query";

  // Every settings page with what it is set to now. On its own it is the Settings screen; beside an open page
  // (`selected`) it turns into a plain sidebar.
  let { selected }: { selected?: SettingsPageId } = $props();

  const store = useSettings();
  const s = $derived(store.settings.data);
  const plugins = createQuery(() => ({ queryKey: ["plugins"], queryFn: api.plugins }));
  const source = createQuery(() => ({ queryKey: ["plugin-source"], queryFn: api.pluginSource }));
  const browser = createQuery(() => ({ queryKey: ["browser"], queryFn: api.browser }));
  const sessions = createQuery(() => ({ queryKey: ["auth-sessions"], queryFn: api.sessions }));
  const local = createQuery(() => ({ queryKey: LOCAL_KEY, queryFn: api.local }));
  const sync = createQuery(() => ({ queryKey: ["sync"], queryFn: api.sync }));
  const auth = createQuery(() => ({ queryKey: ["auth-info"], queryFn: api.authStatus }));

  const unsaved = $derived(
    !!profileDraft.value &&
      !!profileDraft.base &&
      sourceProfileChanges(profileDraft.value, profileDraft.base) > 0,
  );

  const summaries = $derived<Record<SettingsPageId, Summary | null>>({
    general: generalSummary(cast.name, cast.receiver),
    player: playerSummary(prefs.value),
    subtitles: subtitleSummary(prefs.value),
    plugins: pluginsSummary(plugins.data, source.data),
    local: localSummary(local.data),
    autoplay: s ? autoplaySummary(s) : null,
    priority: s ? prioritySummary(s, unsaved) : null,
    downloads: s ? downloadsSummary(s, store.status.data?.downloads) : null,
    "desktop-player": s ? desktopPlayerSummary(s, store.status.data) : null,
    browser: browserSummary(browser.data),
    sync: syncSummary(sync.data),
    devices: devicesSummary(sessions.data),
  });

  const groups: { scope: SettingsScope; label: string }[] = [
    { scope: "browser", label: "This browser" },
    { scope: "server", label: "Server" },
    { scope: "account", label: "Account" },
  ];
</script>

<nav class={{ sidebar: selected !== undefined }} aria-label="Settings pages">
  {#each groups as group (group.scope)}
    <section aria-labelledby="settings-group-{group.scope}">
      <h2 id="settings-group-{group.scope}">
        {group.label}{#if group.scope === "server"}<span
            >{auth.data?.serverName ? `${auth.data.serverName}, shared` : "Shared"} by every device</span
          >{/if}
      </h2>
      <div class={["rows", { "rows-card": selected === undefined }]}>
        {#each SETTINGS_PAGES.filter((p) => p.scope === group.scope) as p (p.id)}
          {@const summary = summaries[p.id]}
          <!-- Beside an open page the list stays, so focus stays on the row you picked. -->
          <a
            href={settingsHref(p.id)}
            data-sveltekit-reset={selected !== undefined ? "false" : undefined}
            aria-current={selected === p.id ? "page" : undefined}
          >
            <span class="row-tile"><p.icon size={20} strokeWidth={1.8} aria-hidden="true" /></span>
            <span class="copy">
              <span class="title">{p.title}</span>
              <span class={["summary", summary?.tone]}>{summary?.text ?? ""}</span>
            </span>
            <ChevronRight class="chevron" size={18} strokeWidth={1.8} aria-hidden="true" />
          </a>
        {/each}
      </div>
    </section>
  {/each}
</nav>

<style>
  nav {
    display: grid;
    gap: 24px;
  }
  h2 {
    display: flex;
    flex-wrap: wrap;
    align-items: baseline;
    gap: 2px 8px;
    margin: 0 0 8px;
    padding-inline: 16px;
    color: var(--muted);
    font-size: var(--fs-body-sm);
    font-weight: 600;
    letter-spacing: 0;
  }
  h2 span {
    font-weight: 400;
  }
  .rows {
    display: grid;
  }
  a {
    /* The hairline above starts where the text does. */
    --inset: 66px;
    display: flex;
    align-items: center;
    gap: 14px;
    min-height: 56px;
    padding: 14px 14px 14px 16px;
    transition: background-color 150ms;
  }
  a:active {
    background: var(--surface-3);
  }
  @media (hover: hover) {
    a:hover {
      background: var(--surface-2);
    }
  }
  a:focus-visible {
    z-index: 1;
    outline-offset: -2px;
  }
  .copy {
    display: grid;
    flex: 1;
    gap: 2px;
    min-width: 0;
  }
  .title {
    font-size: var(--fs-body-app);
    font-weight: 500;
    line-height: 20px;
  }
  .summary {
    /* Holds its line while the value loads, so the list doesn't shift. */
    min-height: 20px;
    overflow: hidden;
    color: var(--muted);
    font-size: var(--fs-body);
    line-height: 20px;
    text-overflow: ellipsis;
    white-space: nowrap;
  }
  .summary.warning {
    color: var(--warning);
  }
  .summary.danger {
    color: var(--danger);
  }
  a :global(.chevron) {
    color: var(--muted);
  }

  /* Beside an open page: no cards, so the page's own rows lead. */
  .sidebar h2 {
    margin-bottom: 6px;
    padding-inline: 12px;
  }
  .sidebar h2 span {
    display: none;
  }
  .sidebar .rows {
    gap: 2px;
  }
  .sidebar a {
    padding: 8px 12px;
    border-radius: var(--radius-control);
  }
  .sidebar .title {
    font-size: var(--fs-body);
  }
  .sidebar .summary {
    font-size: var(--fs-body-sm);
  }
  .sidebar a :global(.chevron) {
    display: none;
  }
  .sidebar a:hover {
    background: var(--surface);
  }
  .sidebar a[aria-current="page"] {
    background: var(--accent-soft);
  }
  .sidebar a[aria-current="page"] .title {
    color: var(--accent);
  }
  .sidebar a[aria-current="page"] .summary {
    color: var(--text);
  }
</style>
