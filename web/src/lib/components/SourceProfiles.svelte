<script lang="ts">
  import { Minus, Plus, RotateCcw, Pencil, Check, Search, X, ChevronDown } from "@lucide/svelte";
  import { useQueryClient } from "@tanstack/svelte-query";
  import { api } from "../api";
  import { QUALITIES } from "../ranking";
  import { toasts } from "../toast.svelte";
  import type { Settings, SourceProfile } from "../types";

  let {
    settings,
    knownSources = [],
    showPreview = true,
  }: { settings: Settings; knownSources?: string[]; showPreview?: boolean } = $props();
  const client = useQueryClient();
  const active = $derived(settings.source_profiles.find((p) => p.id === settings.source_profile));
  let draft = $state<SourceProfile | null>(null);
  let saving = $state(false);
  let error = $state<string | null>(null);
  let sourceName = $state("");
  let keywordText = $state("");
  let search = $state("");
  let addedNames = $state<string[]>([]);
  let announcement = $state("");
  let resetBackup = $state<SourceProfile | null>(null);
  let previewSource = $state("");
  let previewQuality = $state(1080);
  const shown = $derived(draft ?? active);
  const names = $derived(
    [
      ...new Set([
        ...knownSources,
        ...addedNames,
        ...settings.source_profiles.flatMap((profile) => Object.keys(profile.sourcePriorities)),
        ...Object.keys(shown?.sourcePriorities ?? {}),
      ]),
    ].sort(),
  );

  /** A source is customized when this profile (saved or being edited) lists it; the rest use the default 1. */
  const isCustom = (name: string) =>
    shown?.sourcePriorities[name] !== undefined || active?.sourcePriorities[name] !== undefined;
  const customCount = $derived(names.filter(isCustom).length);
  /** The filter only earns its place when it would actually hide something. */
  const showFilter = $derived(names.length > 5 && customCount > 0 && customCount < names.length);
  let filterChoice = $state<"custom" | "all" | null>(null);
  const filter = $derived(showFilter ? (filterChoice ?? "custom") : "all");
  /**
   * Customized sources first, best first, then the defaults A–Z. Ordering reads the saved profile, not the draft, so a
   * row stays put while you step its value; sources you just added float to the top of their group.
   */
  const sourceRows = $derived.by(() => {
    const query = search.trim().toLowerCase();
    const rank = (name: string) => active?.sourcePriorities[name] ?? 1e6;
    return names
      .filter((name) => name.toLowerCase().includes(query))
      .map((name) => ({ name, custom: isCustom(name) }))
      .filter((row) => query || filter === "all" || row.custom)
      .sort(
        (a, b) =>
          Number(b.custom) - Number(a.custom) ||
          (a.custom ? rank(b.name) - rank(a.name) : 0) ||
          a.name.localeCompare(b.name),
      );
  });
  const sourceChanged = (name: string) =>
    draft !== null && draft.sourcePriorities[name] !== active?.sourcePriorities[name];
  const qualityValue = (
    profile: SourceProfile | null | undefined,
    value: number,
    fallback: number,
  ) => profile?.qualityPriorities[value] ?? fallback;
  const qualityChanged = (q: (typeof QUALITIES)[number]) =>
    draft !== null &&
    qualityValue(draft, q.value, q.priority) !== qualityValue(active, q.value, q.priority);
  const keywordChanged = (keyword: string) =>
    draft !== null &&
    draft.keywordPriorities[keyword] !== (active?.keywordPriorities ?? {})[keyword];
  const previewSourcePriority = $derived(shown?.sourcePriorities[previewSource] ?? 1);
  const previewQualityPriority = $derived(
    shown?.qualityPriorities[previewQuality] ??
      QUALITIES.find((q) => q.value === previewQuality)?.priority ??
      0,
  );
  const previewTotal = $derived(previewSourcePriority + previewQualityPriority);
  const changeCount = $derived.by(() => {
    if (!draft || !active) return 0;
    const sources = new Set([
      ...Object.keys(active.sourcePriorities),
      ...Object.keys(draft.sourcePriorities),
    ]);
    const keywords = new Set([
      ...Object.keys(active.keywordPriorities ?? {}),
      ...Object.keys(draft.keywordPriorities),
    ]);
    return (
      Number(draft.name.trim() !== active.name) +
      [...keywords].filter(
        (k) => draft!.keywordPriorities[k] !== (active.keywordPriorities ?? {})[k],
      ).length +
      Number(draft.hideFailedSources !== active.hideFailedSources) +
      Number(draft.hideNegativeSources !== active.hideNegativeSources) +
      [...sources].filter((name) => draft!.sourcePriorities[name] !== active.sourcePriorities[name])
        .length +
      QUALITIES.filter(
        (q) =>
          (draft!.qualityPriorities[q.value] ?? q.priority) !==
          (active.qualityPriorities[q.value] ?? q.priority),
      ).length
    );
  });

  function resetProfile() {
    if (!draft) return;
    resetBackup = structuredClone($state.snapshot(draft));
    draft.sourcePriorities = {};
    draft.qualityPriorities = {};
    draft.keywordPriorities = {};
    draft.hideFailedSources = false;
    draft.hideNegativeSources = false;
    announcement = "Priorities and visibility reset. Save to apply, or undo the reset.";
  }

  function edit() {
    if (!active) return;
    draft = {
      ...active,
      sourcePriorities: { ...active.sourcePriorities },
      qualityPriorities: { ...active.qualityPriorities },
      keywordPriorities: { ...active.keywordPriorities },
    };
    sourceName = "";
    keywordText = "";
    resetBackup = null;
    announcement = "";
    error = null;
  }

  function addKeyword() {
    const keyword = keywordText.trim();
    if (!draft || !keyword) return;
    const existing = Object.keys(draft.keywordPriorities).find(
      (k) => k.toLowerCase() === keyword.toLowerCase(),
    );
    if (existing) {
      announcement = `${existing} is already in this profile.`;
    } else if (Object.keys(draft.keywordPriorities).length >= 50) {
      announcement = "A profile can have at most 50 keywords.";
      return;
    } else {
      draft.keywordPriorities[keyword] = 1;
      resetBackup = null;
      announcement = `Added ${keyword} with priority 1.`;
    }
    keywordText = "";
  }

  async function save(patch: Partial<Settings>) {
    saving = true;
    error = null;
    try {
      client.setQueryData(["settings"], await api.saveSettings(patch));
      draft = null;
      return true;
    } catch (e) {
      error = e instanceof Error ? e.message : String(e);
      return false;
    } finally {
      saving = false;
    }
  }

  async function saveProfile(event: SubmitEvent) {
    event.preventDefault();
    if (!draft || saving || !changeCount) return;
    const profile = { ...draft, name: draft.name.trim() || `Profile ${draft.id}` };
    if (
      await save({
        source_profiles: settings.source_profiles.map((p) => (p.id === profile.id ? profile : p)),
      })
    ) {
      toasts.show("Source profile saved");
    }
  }

  function addSource() {
    const name = sourceName.trim();
    if (!draft || !name) return;
    const exists = draft.sourcePriorities[name] !== undefined;
    draft.sourcePriorities[name] ??= 1;
    if (!addedNames.includes(name)) addedNames = [...addedNames, name];
    search = "";
    resetBackup = null;
    announcement = exists
      ? `${name} is already in this profile.`
      : `Added ${name} with priority 1.`;
    sourceName = "";
  }
</script>

{#snippet priorityControl(
  label: string,
  value: number,
  update: (value: number) => void,
  muted = false,
)}
  {#if draft}
    <div class="stepper">
      <button
        type="button"
        aria-label="Lower priority for {label}"
        disabled={value <= -1000}
        onclick={() => {
          resetBackup = null;
          update(Math.max(-1000, value - 1));
        }}><Minus size={16} /></button
      >
      <input
        type="number"
        min="-1000"
        max="1000"
        step="1"
        required
        aria-label="Priority for {label}"
        {value}
        oninput={(event) => {
          resetBackup = null;
          if (event.currentTarget.validity.valid) update(Number(event.currentTarget.value));
        }}
      />
      <button
        type="button"
        aria-label="Raise priority for {label}"
        disabled={value >= 1000}
        onclick={() => {
          resetBackup = null;
          update(Math.min(1000, value + 1));
        }}><Plus size={16} /></button
      >
    </div>
  {:else}
    <span class={["score", { muted, negative: value < 0 }]}>{value}</span>
  {/if}
{/snippet}

{#snippet row(
  label: string,
  value: number,
  update: (value: number) => void,
  opts: {
    changed: boolean;
    note?: string;
    muted?: boolean;
    /** Keep the action's column when this row has none, so values stay aligned while editing. */
    reserve?: boolean;
    action?: { icon: "reset" | "remove"; label: string; title: string; run: () => void };
  },
)}
  <div class={["priority-row", { changed: opts.changed }]}>
    <div class="source-label">
      <span>{label}</span>
      {#if opts.note}<small class={{ pending: opts.changed }}>{opts.note}</small>{/if}
    </div>
    {@render priorityControl(label, value, update, opts.muted)}
    {#if draft && opts.action !== undefined}
      <button
        class="icon-button"
        type="button"
        aria-label={opts.action.label}
        title={opts.action.title}
        onclick={() => {
          opts.action?.run();
          resetBackup = null;
        }}
      >
        {#if opts.action.icon === "reset"}<RotateCcw size={15} />{:else}<X size={15} />{/if}
      </button>
    {:else if draft && opts.reserve}
      <span class="icon-slot" aria-hidden="true"></span>
    {/if}
  </div>
{/snippet}

<div class={["profiles", { "in-sources": !showPreview }]}>
  <div class="profile-picker">
    <label class="stack">
      <span>Active source profile</span>
      <select
        value={settings.source_profile}
        disabled={saving || draft !== null}
        onchange={(e) => save({ source_profile: Number(e.currentTarget.value) })}
      >
        {#each settings.source_profiles as profile (profile.id)}
          <option value={profile.id}>{profile.name}</option>
        {/each}
      </select>
    </label>
    {#if !draft}
      <button class="btn" onclick={edit} disabled={saving || !active}
        ><Pencil size={16} /> Edit profile</button
      >
    {:else}
      <span class="editing-status">{changeCount ? "Unsaved changes" : "Editing profile"}</span>
    {/if}
  </div>
  <p class="hint">
    Applies to auto-play, fallback and source pickers. Changing profiles keeps the current stream
    playing.
  </p>

  {#if shown && (showPreview || draft)}
    {#if showPreview}
      <details class="priority-guide">
        <summary
          ><span
            ><strong>Higher priorities play first</strong><small
              >Source + quality = video priority. Preview a combination.</small
            ></span
          ><ChevronDown size={18} /></summary
        >
        <div class="preview-controls">
          <label class="stack"
            >Source
            <select bind:value={previewSource}>
              <option value="">Unlisted source (default)</option>
              {#each names as name (name)}<option value={name}>{name}</option>{/each}
            </select>
          </label>
          <label class="stack"
            >Quality
            <select bind:value={previewQuality}>
              {#each QUALITIES as quality (quality.value)}<option value={quality.value}
                  >{quality.label}</option
                >{/each}
            </select>
          </label>
        </div>
        <div class="preview-result" aria-live="polite">
          <div class="formula">
            <span class="term"><small>Source</small><b>{previewSourcePriority}</b></span>
            <span class="op" aria-hidden="true">+</span>
            <span class="term"><small>Quality</small><b>{previewQualityPriority}</b></span>
            <span class="op" aria-hidden="true">=</span>
            <span class="term total"><small>Video priority</small><b>{previewTotal}</b></span>
          </div>
          <span class="outcome"
            >{previewTotal < 0 && shown.hideNegativeSources
              ? "Hidden and skipped in auto-play"
              : previewTotal >= 10
                ? "Starts auto-play immediately"
                : "Uses your usual wait settings"}</span
          >
        </div>
        <p class="hint">
          A total of 10 or more starts auto-play immediately, and keyword matches add to it. This
          preview uses {draft ? "your unsaved changes" : "the selected profile"}.
        </p>
      </details>
    {/if}
    <form onsubmit={saveProfile}>
      <fieldset
        disabled={saving}
        oninput={() => {
          resetBackup = null;
        }}
      >
        {#if draft}
          <label class="stack profile-name"
            >Profile name
            <input bind:value={draft.name} maxlength="80" placeholder="Profile {draft.id}" />
          </label>
        {/if}

        <div class="priority-columns">
          <section aria-labelledby="source-priorities-title">
            <div class="group-heading">
              <h3 id="source-priorities-title">Source priorities</h3>
              <span class="column-label">Higher = preferred</span>
            </div>
            <p class="hint">Unlisted sources use 1. Names must match the source labels exactly.</p>
            {#if names.length > 5 || search}
              <div class="source-tools">
                <div class="source-search">
                  <Search size={16} />
                  <input
                    type="search"
                    aria-label="Find a source"
                    placeholder="Find a source…"
                    bind:value={search}
                  />
                  {#if search}<button
                      type="button"
                      class="icon-button"
                      aria-label="Clear source search"
                      onclick={() => {
                        search = "";
                      }}><X size={16} /></button
                    >{/if}
                </div>
                {#if showFilter}
                  <div class="segmented" role="group" aria-label="Sources to show">
                    <button
                      type="button"
                      aria-pressed={filter === "custom"}
                      onclick={() => (filterChoice = "custom")}
                      >Customized <span>{customCount}</span></button
                    >
                    <button
                      type="button"
                      aria-pressed={filter === "all"}
                      onclick={() => (filterChoice = "all")}>All <span>{names.length}</span></button
                    >
                  </div>
                {/if}
              </div>
              {#if search}
                <p class="search-count">{sourceRows.length} of {names.length} sources</p>
              {/if}
            {/if}
            <div class="priority-list">
              {#each sourceRows as { name, custom }, i (name)}
                {#if i > 0 && !custom && sourceRows[i - 1].custom}
                  <p class="list-label">Default priority · 1</p>
                {/if}
                {@const changed = sourceChanged(name)}
                {@render row(
                  name,
                  shown.sourcePriorities[name] ?? 1,
                  (value) => {
                    if (draft) draft.sourcePriorities[name] = value;
                  },
                  {
                    changed,
                    muted: shown.sourcePriorities[name] === undefined,
                    reserve: true,
                    note: changed
                      ? active?.sourcePriorities[name] === undefined
                        ? "New"
                        : "Modified"
                      : undefined,
                    action:
                      draft?.sourcePriorities[name] === undefined
                        ? undefined
                        : {
                            icon: "reset",
                            label: `Reset priority for ${name}`,
                            title: "Reset to default (1)",
                            run: () => {
                              if (draft) delete draft.sourcePriorities[name];
                            },
                          },
                  },
                )}
              {:else}
                {#if search}
                  <div class="empty-sources">
                    <strong>No matching sources</strong>
                    <p class="hint">Try a different name or clear the search.</p>
                    <button
                      type="button"
                      class="reset"
                      onclick={() => {
                        search = "";
                      }}>Clear search</button
                    >
                  </div>
                {:else}
                  <div class="empty-sources">
                    <strong>All sources use the default priority</strong>
                    <p class="hint">
                      Open an episode’s sources to see its names here, or add an exact source name{draft
                        ? " below"
                        : " when editing"}.
                    </p>
                    <span class="default-value">Default priority <b>1</b></span>
                  </div>
                {/if}
              {/each}
            </div>
            {#if draft}
              <label class="stack add-label" for="priority-source-name">Add a source</label>
              <div class="add-source">
                <input
                  id="priority-source-name"
                  bind:value={sourceName}
                  maxlength="200"
                  placeholder="Exact source name"
                  onkeydown={(e) => {
                    if (e.key === "Enter") {
                      e.preventDefault();
                      addSource();
                    }
                  }}
                />
                <button type="button" class="btn" disabled={!sourceName.trim()} onclick={addSource}
                  ><Plus size={16} /> Add</button
                >
              </div>
            {/if}
          </section>

          <div class="side">
            <section aria-labelledby="quality-priorities-title">
              <div class="group-heading">
                <h3 id="quality-priorities-title">Quality priorities</h3>
              </div>
              <p class="hint">Added to the source priority for each video link.</p>
              <div class="priority-list">
                {#each QUALITIES as quality (quality.value)}
                  {@const value = qualityValue(shown, quality.value, quality.priority)}
                  {@const changed = qualityChanged(quality)}
                  {@render row(
                    quality.label,
                    value,
                    (next) => {
                      if (draft) draft.qualityPriorities[quality.value] = next;
                    },
                    {
                      changed,
                      muted: value === quality.priority,
                      note: changed
                        ? "Modified"
                        : value === quality.priority
                          ? undefined
                          : `Default ${quality.priority}`,
                    },
                  )}
                {/each}
              </div>
            </section>

            <section class="keywords" aria-labelledby="keyword-priorities-title">
              <div class="group-heading">
                <h3 id="keyword-priorities-title">Keyword priorities</h3>
              </div>
              <p class="hint">
                Added once to a link's priority when its name or source contains the keyword,
                ignoring case. Use it to tell apart links from the same source, such as <b>x265</b>
                (+5) over <b>REMUX</b> (−5). Applies to playback and downloads.
              </p>
              <div class="priority-list">
                {#each Object.keys(shown.keywordPriorities ?? {}).sort() as keyword (keyword)}
                  {@const changed = keywordChanged(keyword)}
                  {@render row(
                    keyword,
                    shown.keywordPriorities[keyword],
                    (value) => {
                      if (draft) draft.keywordPriorities[keyword] = value;
                    },
                    {
                      changed,
                      note: changed
                        ? (active?.keywordPriorities ?? {})[keyword] === undefined
                          ? "New"
                          : "Modified"
                        : undefined,
                      action: {
                        icon: "remove",
                        label: `Remove keyword ${keyword}`,
                        title: "Remove keyword",
                        run: () => {
                          if (draft) delete draft.keywordPriorities[keyword];
                        },
                      },
                    },
                  )}
                {:else}
                  <div class="empty-sources">
                    <strong>No keywords</strong>
                    <p class="hint">
                      Links are ranked by source and quality only{draft
                        ? "."
                        : ". Edit the profile to add keywords."}
                    </p>
                  </div>
                {/each}
              </div>
              {#if draft}
                <label class="stack add-label" for="priority-keyword">Add a keyword</label>
                <div class="add-source">
                  <input
                    id="priority-keyword"
                    bind:value={keywordText}
                    maxlength="100"
                    placeholder="e.g. x265, HEVC, REMUX"
                    onkeydown={(e) => {
                      if (e.key === "Enter") {
                        e.preventDefault();
                        addKeyword();
                      }
                    }}
                  />
                  <button
                    type="button"
                    class="btn"
                    disabled={!keywordText.trim()}
                    onclick={addKeyword}><Plus size={16} /> Add</button
                  >
                </div>
              {/if}
            </section>
          </div>
        </div>

        <section class="visibility" aria-labelledby="priority-visibility-title">
          <h3 id="priority-visibility-title">Visibility</h3>
          {#if draft}
            <label class="check">
              <span
                ><b>Hide failed sources</b><small
                  >Hide links that failed in this playback session.</small
                ></span
              >
              <input type="checkbox" role="switch" bind:checked={draft.hideFailedSources} />
            </label>
            <label class="check">
              <span
                ><b>Hide negative-priority sources</b><small
                  >Hide links with a negative total priority and skip them in auto-play.</small
                ></span
              >
              <input type="checkbox" role="switch" bind:checked={draft.hideNegativeSources} />
            </label>
          {:else}
            <div class="visibility-summary">
              <span>Hide failed sources</span><b>{shown.hideFailedSources ? "On" : "Off"}</b>
            </div>
            <div class="visibility-summary">
              <span>Hide negative-priority sources</span><b
                >{shown.hideNegativeSources ? "On" : "Off"}</b
              >
            </div>
          {/if}
          <p class="hint">The current stream always stays visible.</p>
        </section>
        {#if draft}
          <div class="reset-area">
            {#if resetBackup}
              <span class="hint">Profile reset to defaults.</span>
              <button
                class="reset"
                type="button"
                onclick={() => {
                  draft = resetBackup;
                  resetBackup = null;
                  announcement = "Reset undone.";
                }}>Undo reset</button
              >
            {:else}
              <button class="reset" type="button" onclick={resetProfile}
                ><RotateCcw size={15} /> Reset priorities and visibility</button
              >
            {/if}
          </div>
        {/if}
        <p class="announcement" role="status">{announcement}</p>
      </fieldset>
      {#if draft}
        <div class="save-bar">
          {#if error}<p class="error" role="alert">Could not save: {error}. Try again.</p>{/if}
          <div class="actions">
            <span class={["save-status", { pending: changeCount > 0 }]} role="status"
              >{saving
                ? "Saving profile…"
                : changeCount
                  ? `${changeCount} unsaved ${changeCount === 1 ? "change" : "changes"}`
                  : "No changes yet"}</span
            >
            <button
              class="btn"
              type="button"
              disabled={saving}
              onclick={() => {
                draft = null;
                error = null;
                announcement = "";
                resetBackup = null;
              }}>Cancel</button
            >
            <button class="btn primary" type="submit" disabled={saving || !changeCount}
              ><Check size={16} />{saving ? "Saving…" : "Save changes"}</button
            >
          </div>
        </div>
      {/if}
    </form>
  {/if}
  {#if error && !draft}<p class="error" role="alert">Could not save: {error}. Try again.</p>{/if}
</div>

<style>
  .profiles {
    min-width: 0;
    container-type: inline-size;
  }
  .profile-picker {
    display: flex;
    align-items: end;
    flex-wrap: wrap;
    gap: 12px;
  }
  .stack {
    display: grid;
    gap: 8px;
    font-size: 13px;
    color: var(--muted);
  }
  .profile-picker label {
    flex: 1 1 220px;
  }
  .profile-picker select {
    width: 100%;
  }
  .editing-status {
    padding: 12px 0;
    color: var(--accent);
    font-size: 13px;
  }
  .hint {
    color: var(--muted);
    font-size: 13px;
    line-height: 1.6;
    margin: 8px 0 0;
    max-width: 70ch;
  }
  .priority-guide {
    margin: 24px 0;
    padding: 16px 20px;
    border-radius: 12px;
    background: var(--surface-2);
  }
  .priority-guide summary {
    display: flex;
    align-items: center;
    justify-content: space-between;
    gap: 16px;
    cursor: pointer;
    list-style: none;
    min-height: 44px;
  }
  .priority-guide summary::-webkit-details-marker {
    display: none;
  }
  .priority-guide summary span {
    display: grid;
    gap: 4px;
    font-size: 14px;
  }
  .priority-guide summary small {
    font-size: 13px;
    color: var(--muted);
    line-height: 1.5;
  }
  .priority-guide summary :global(svg) {
    flex-shrink: 0;
  }
  .priority-guide[open] summary :global(svg) {
    transform: rotate(180deg);
  }
  .preview-controls {
    display: grid;
    grid-template-columns: minmax(0, 1fr) minmax(0, 1fr);
    gap: 12px;
    margin-top: 20px;
  }
  .preview-controls select {
    width: 100%;
  }
  .preview-result {
    display: flex;
    flex-wrap: wrap;
    align-items: center;
    gap: 12px 20px;
    margin-top: 16px;
  }
  .formula {
    display: flex;
    align-items: center;
    gap: 8px;
  }
  .term {
    display: grid;
    gap: 2px;
    min-width: 64px;
    padding: 8px 12px;
    border-radius: 8px;
    background: var(--surface-3);
  }
  .term small {
    font-size: 11px;
    color: var(--muted);
  }
  .term b {
    font-size: 18px;
    font-weight: 600;
    line-height: 1.2;
    font-variant-numeric: tabular-nums;
  }
  .term.total {
    background: var(--accent-soft);
  }
  .term.total b {
    color: var(--accent);
  }
  .op {
    color: var(--muted);
  }
  .outcome {
    color: var(--muted);
    font-size: 13px;
  }
  .source-tools {
    display: flex;
    flex-wrap: wrap;
    gap: 8px;
    margin-top: 16px;
  }
  .source-search {
    display: flex;
    align-items: center;
    flex: 1 1 200px;
    gap: 8px;
    border: 1px solid var(--line);
    border-radius: 8px;
    padding-left: 12px;
    color: var(--muted);
  }
  .segmented {
    display: flex;
    gap: 2px;
    padding: 2px;
    border: 1px solid var(--line);
    border-radius: 8px;
    background: var(--surface-2);
  }
  .segmented button {
    display: inline-flex;
    align-items: center;
    gap: 6px;
    min-height: 40px;
    padding: 0 12px;
    border-radius: 6px;
    color: var(--muted);
    font-size: 13px;
    font-weight: 500;
    transition:
      background 0.15s,
      color 0.15s;
  }
  .segmented button:hover:not([aria-pressed="true"]) {
    color: var(--text);
    background: var(--surface-3);
  }
  .segmented button[aria-pressed="true"] {
    background: var(--accent-soft);
    color: var(--accent);
  }
  .segmented span {
    font-variant-numeric: tabular-nums;
    font-size: 12px;
    opacity: 0.8;
  }
  .source-search input {
    width: 0;
    flex: 1;
    background: transparent;
    border: 0;
    min-height: 44px;
  }
  .source-search :global(svg) {
    flex-shrink: 0;
  }
  .search-count {
    color: var(--muted);
    font-size: 12px;
    margin: 8px 0 0;
  }
  .priority-row.changed .stepper {
    border-color: var(--accent);
  }
  .source-label small.pending {
    color: var(--accent);
  }
  .reset-area {
    display: flex;
    align-items: center;
    flex-wrap: wrap;
    gap: 12px;
    margin-top: 20px;
  }
  .announcement {
    color: var(--muted);
    font-size: 13px;
    line-height: 1.5;
  }
  .announcement:empty {
    display: none;
  }
  .save-bar {
    position: sticky;
    bottom: calc(var(--nav-h) + var(--safe-b) + 12px);
    background: var(--surface-2);
    z-index: 5;
    margin: 24px 0 12px;
    padding: 12px;
    border-radius: 12px;
    box-shadow: 0 8px 24px rgb(0 0 0 / 0.3);
  }
  .save-status {
    margin-right: auto;
    font-size: 13px;
    line-height: 1.5;
    font-variant-numeric: tabular-nums;
    color: var(--muted);
  }
  .save-status.pending {
    color: var(--text);
  }
  .save-bar .error {
    margin: 0 0 12px;
    overflow-wrap: anywhere;
  }
  .save-bar .btn {
    min-height: 44px;
    background: transparent;
  }
  .save-bar .btn:hover:not(:disabled) {
    background: var(--surface-3);
  }
  .save-bar .btn.primary {
    background: var(--accent);
  }
  .save-bar .btn.primary:disabled {
    background: var(--surface-3);
    color: var(--muted);
    opacity: 1;
    filter: none;
  }
  :global(.shell.with-bar) .save-bar {
    bottom: calc(var(--nav-h) + var(--bar-h) + var(--safe-b) + 12px);
  }
  @media (min-width: 900px) {
    .save-bar {
      bottom: 12px;
    }
    :global(.shell.with-bar) .save-bar {
      bottom: calc(var(--bar-h) + 12px);
    }
  }
  @container (max-width: 450px) {
    .save-status {
      grid-column: 1 / -1;
    }
    .save-bar .actions {
      display: grid;
      grid-template-columns: minmax(0, 1fr) minmax(0, 1.35fr);
    }
    .save-bar .btn {
      padding-inline: 12px;
    }
    .preview-controls {
      grid-template-columns: minmax(0, 1fr);
    }
    .term {
      min-width: 0;
      padding-inline: 10px;
    }
  }
  .profiles.in-sources .save-bar {
    bottom: 8px;
  }
  .priority-guide .hint {
    margin-top: 4px;
  }
  .priority-guide strong {
    font-weight: 600;
  }
  fieldset {
    border: 0;
    margin: 0;
    padding: 0;
    min-width: 0;
  }
  .profile-name {
    max-width: 420px;
    margin-bottom: 28px;
  }
  .priority-columns {
    display: grid;
    grid-template-columns: minmax(0, 1fr);
    gap: 40px;
  }
  .side {
    display: grid;
    align-content: start;
    gap: 40px;
    min-width: 0;
  }
  section {
    min-width: 0;
  }
  h3 {
    font-size: 15px;
    font-weight: 600;
    margin: 0;
  }
  .group-heading {
    display: flex;
    justify-content: space-between;
    align-items: baseline;
    gap: 12px;
  }
  .column-label {
    font-size: 12px;
    color: var(--muted);
  }
  .priority-list {
    margin-top: 16px;
    border-top: 1px solid var(--line);
  }
  .priority-row {
    display: flex;
    align-items: center;
    gap: 12px;
    min-height: 52px;
    padding: 4px 0;
    border-bottom: 1px solid var(--line);
  }
  .list-label {
    margin: 0;
    padding: 20px 0 8px;
    border-bottom: 1px solid var(--line);
    color: var(--muted);
    font-size: 12px;
    font-weight: 500;
  }
  .priority-row > span:first-child,
  .source-label {
    flex: 1;
    min-width: 0;
    overflow-wrap: anywhere;
    font-size: 14px;
  }
  .source-label {
    display: grid;
    gap: 3px;
  }
  .source-label small {
    font-size: 11px;
    color: var(--muted);
  }
  .score {
    font-size: 14px;
    font-weight: 600;
    font-variant-numeric: tabular-nums;
    text-align: center;
    min-width: 48px;
  }
  .score.muted {
    font-weight: 400;
    color: var(--muted);
  }
  .score.negative {
    color: var(--danger);
  }
  .icon-slot {
    flex-shrink: 0;
    width: 36px;
  }
  .stepper {
    display: flex;
    align-items: center;
    flex-shrink: 0;
    border: 1px solid var(--line);
    border-radius: 8px;
    background: var(--surface-2);
    transition: border-color 0.15s;
  }
  .stepper button,
  .icon-button {
    display: inline-flex;
    justify-content: center;
    align-items: center;
    min-width: 36px;
    min-height: 44px;
    border-radius: 7px;
    color: var(--muted);
  }
  .stepper button:hover:not(:disabled),
  .icon-button:hover:not(:disabled),
  .reset:hover:not(:disabled) {
    color: var(--text);
    background: var(--surface-3);
  }
  .stepper input {
    width: 58px;
    min-width: 0;
    min-height: 44px;
    padding: 4px 0;
    border: 0;
    background: transparent;
    text-align: center;
    font-variant-numeric: tabular-nums;
    border-radius: 0;
    appearance: textfield;
    -moz-appearance: textfield;
  }
  .stepper input::-webkit-inner-spin-button,
  .stepper input::-webkit-outer-spin-button {
    -webkit-appearance: none;
    margin: 0;
  }
  .stepper input:focus-visible {
    outline-offset: -2px;
  }
  button:disabled {
    opacity: 0.4;
    cursor: not-allowed;
  }
  .empty-sources {
    padding: 24px 0;
  }
  .empty-sources strong {
    font-size: 14px;
    font-weight: 500;
  }
  .default-value {
    display: inline-flex;
    gap: 16px;
    align-items: center;
    font-size: 12px;
    color: var(--muted);
    margin-top: 16px;
  }
  .default-value b {
    color: var(--text);
    font-variant-numeric: tabular-nums;
  }
  .add-label {
    margin-top: 20px;
  }
  .add-source {
    display: flex;
    gap: 8px;
    margin-top: 8px;
  }
  .add-source input {
    width: 0;
    min-width: 0;
    flex: 1;
  }
  .visibility {
    margin-top: 32px;
    padding-top: 24px;
    border-top: 1px solid var(--line);
  }
  .visibility h3 {
    margin-bottom: 12px;
  }
  .check,
  .visibility-summary {
    display: flex;
    justify-content: space-between;
    gap: 20px;
    align-items: center;
    min-height: 56px;
    font-size: 14px;
    padding: 10px 0;
  }
  .check {
    cursor: pointer;
  }
  .check span {
    display: grid;
    gap: 4px;
  }
  .check b,
  .visibility-summary b {
    font-weight: 500;
  }
  .check small {
    color: var(--muted);
    font-size: 13px;
    line-height: 1.5;
  }
  .check input {
    appearance: none;
    flex-shrink: 0;
    width: 46px;
    height: 28px;
    padding: 0;
    border: 1px solid var(--muted);
    border-radius: 999px;
    background: var(--surface-3);
    position: relative;
    cursor: pointer;
  }
  .check input::after {
    content: "";
    position: absolute;
    top: 2px;
    left: 2px;
    width: 22px;
    height: 22px;
    border-radius: 50%;
    background: var(--text);
  }
  .check input:checked {
    background: var(--accent);
    border-color: var(--accent);
  }
  .check input:checked::after {
    transform: translateX(18px);
  }
  .check input:disabled {
    opacity: 0.5;
    cursor: wait;
  }
  .visibility-summary {
    min-height: 40px;
  }
  .visibility-summary b {
    color: var(--muted);
  }
  .actions {
    display: flex;
    flex-wrap: wrap;
    gap: 10px;
    align-items: center;
  }
  .reset {
    display: inline-flex;
    align-items: center;
    gap: 8px;
    min-height: 44px;
    color: var(--muted);
    padding: 8px;
    border-radius: 8px;
    font-size: 13px;
  }
  .error {
    color: var(--danger);
    font-size: 13px;
    margin-top: 16px;
  }
  @container (min-width: 720px) {
    .priority-columns {
      grid-template-columns: minmax(0, 1.15fr) minmax(0, 1fr);
      gap: 48px;
    }
  }
  @media (prefers-reduced-motion: reduce) {
    .stepper,
    .segmented button {
      transition: none;
    }
  }
  @container (max-width: 300px) {
    .priority-row {
      flex-wrap: wrap;
      gap: 8px;
    }
    .source-label {
      flex-basis: calc(100% - 52px);
    }
    .priority-row .stepper {
      order: 2;
      margin-bottom: 4px;
    }
    .reset {
      margin-left: 0;
    }
  }
</style>
