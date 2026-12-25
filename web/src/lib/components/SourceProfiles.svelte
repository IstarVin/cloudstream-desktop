<script lang="ts">
  import { ChevronDown, Minus, Pencil, Plus, RotateCcw, Search, X } from "@lucide/svelte";
  import { useQueryClient } from "@tanstack/svelte-query";
  import { untrack } from "svelte";
  import { api } from "../api";
  import { QUALITIES } from "../ranking";
  import { rebaseProfile, sourceProfileChanges } from "../settings/profile";
  import { toasts } from "../toast.svelte";
  import type { Settings, SourceProfile } from "../types";
  import Group from "./settings/ui/Group.svelte";
  import Row from "./settings/ui/Row.svelte";
  import SelectRow from "./settings/ui/SelectRow.svelte";
  import SwitchRow from "./settings/ui/SwitchRow.svelte";
  import TextRow from "./settings/ui/TextRow.svelte";

  let {
    settings,
    knownSources = [],
    showPreview = true,
    draft = $bindable(null),
    base = $bindable(null),
  }: {
    settings: Settings;
    knownSources?: string[];
    showPreview?: boolean;
    /** The edits so far. Bind it, and [base], to keep them when this component goes away. */
    draft?: SourceProfile | null;
    /** The saved profile the edits started from. */
    base?: SourceProfile | null;
  } = $props();
  const client = useQueryClient();
  /** The saved profile on screen: the one being edited, even if another device has switched profiles since. */
  const active = $derived(
    settings.source_profiles.find((p) => p.id === (draft?.id ?? settings.source_profile)),
  );
  let saving = $state(false);
  let error = $state<string | null>(null);
  let sourceName = $state("");
  let keywordText = $state("");
  let search = $state("");
  let addedNames = $state<string[]>([]);
  let announcement = $state("");
  let resetBackup = $state<SourceProfile | null>(null);
  let guideOpen = $state(false);
  let previewSource = $state("");
  let previewQuality = $state(1080);
  const shown = $derived(draft ?? active);
  const profiles = $derived(settings.source_profiles.map((p) => ({ value: p.id, label: p.name })));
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
  /** Links that don't say their quality come last. */
  const bestFirst = [...QUALITIES].reverse();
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
  const changeCount = $derived(draft && base ? sourceProfileChanges(draft, base) : 0);

  // The profile can change elsewhere while it is edited here: keep these edits and take the rest.
  $effect(() => {
    const saved = active && $state.snapshot(active);
    if (!saved) return;
    untrack(() => {
      if (!draft || !base || !sourceProfileChanges(saved, base)) return;
      const before = $state.snapshot(base);
      draft = rebaseProfile($state.snapshot(draft), before, saved);
      if (resetBackup) resetBackup = rebaseProfile($state.snapshot(resetBackup), before, saved);
      base = saved;
    });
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
    base = structuredClone($state.snapshot(active));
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

  async function save(patch: () => Partial<Settings> | Promise<Partial<Settings>>) {
    saving = true;
    error = null;
    try {
      client.setQueryData(["settings"], await api.saveSettings(await patch()));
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
    if (!draft || !base || saving || !changeCount) return;
    const edited = $state.snapshot(draft);
    edited.name = edited.name.trim() || `Profile ${edited.id}`;
    const before = $state.snapshot(base);
    const saved = await save(async () => {
      // The whole list is sent, so start from what the server has now: an old copy would undo changes made elsewhere.
      const { source_profiles } = await api.settings();
      return {
        source_profiles: source_profiles.map((p) =>
          p.id === edited.id ? rebaseProfile(edited, before, p) : p,
        ),
      };
    });
    if (saved) toasts.show("Source profile saved");
  }

  function cancel() {
    draft = null;
    error = null;
    announcement = "";
    resetBackup = null;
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

  const onEnter = (add: () => void) => (event: KeyboardEvent) => {
    if (event.key !== "Enter") return;
    // Adds the entry instead of submitting the whole profile.
    event.preventDefault();
    add();
  };
</script>

{#snippet stepper(label: string, value: number, update: (value: number) => void, muted: boolean)}
  {#if draft}
    <span class="stepper">
      <button
        type="button"
        aria-label="Lower priority for {label}"
        disabled={value <= -1000}
        onclick={() => {
          resetBackup = null;
          update(Math.max(-1000, value - 1));
        }}><Minus size={16} aria-hidden="true" /></button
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
        }}><Plus size={16} aria-hidden="true" /></button
      >
    </span>
  {:else}
    <span class={["score", { muted, negative: value < 0 }]}>{value}</span>
  {/if}
{/snippet}

{#snippet priority(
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
  <Row {label} compact help={opts.note ? note : undefined} class={{ changed: opts.changed }}>
    {@render stepper(label, value, update, opts.muted ?? false)}
    {#if draft && opts.action}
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
        {#if opts.action.icon === "reset"}<RotateCcw size={16} aria-hidden="true" />{:else}<X
            size={17}
            aria-hidden="true"
          />{/if}
      </button>
    {:else if draft && opts.reserve}
      <span class="icon-slot" aria-hidden="true"></span>
    {/if}
  </Row>
  {#snippet note()}<span class={{ pending: opts.changed }}>{opts.note}</span>{/snippet}
{/snippet}

{#snippet addForm(id: string, label: string, placeholder: string, add: () => void)}
  <div class="add">
    <label for={id}>{label}</label>
    <span class="field">
      {#if id === "priority-source-name"}
        <input
          {id}
          bind:value={sourceName}
          maxlength="200"
          {placeholder}
          onkeydown={onEnter(add)}
        />
      {:else}
        <input
          {id}
          bind:value={keywordText}
          maxlength="100"
          {placeholder}
          onkeydown={onEnter(add)}
        />
      {/if}
      <button
        type="button"
        class="btn"
        disabled={!(id === "priority-source-name" ? sourceName : keywordText).trim()}
        onclick={add}>Add</button
      >
    </span>
  </div>
{/snippet}

<div class={["profiles", { "in-sources": !showPreview, editing: draft !== null }]}>
  {#if !draft}
    {#if showPreview}
      <Group
        note="Auto-play, fallback and the source pickers use this profile. Switching keeps the current stream playing."
      >
        <SelectRow
          label="Active profile"
          value={settings.source_profile}
          options={profiles}
          disabled={saving}
          onchange={(source_profile) => save(() => ({ source_profile }))}
        />
        <Row label="Priorities" help="Change what this profile prefers, avoids and hides.">
          <button class="btn" onclick={edit} disabled={saving || !active}
            ><Pencil size={16} aria-hidden="true" /> Edit</button
          >
        </Row>
      </Group>
    {:else}
      <!-- Above a list of links: one row, so the links stay in view. -->
      <div class="picker">
        <SelectRow
          label="Source profile"
          value={settings.source_profile}
          options={profiles}
          disabled={saving}
          onchange={(source_profile) => save(() => ({ source_profile }))}
        />
        <button
          class="icon-button"
          aria-label="Edit {active?.name ?? 'profile'}"
          title="Edit this profile"
          onclick={edit}
          disabled={saving || !active}><Pencil size={18} aria-hidden="true" /></button
        >
      </div>
    {/if}
  {/if}

  {#if shown && (showPreview || draft)}
    <form onsubmit={saveProfile}>
      <fieldset
        disabled={saving}
        oninput={() => {
          resetBackup = null;
        }}
      >
        {#if draft}
          <Group>
            <TextRow
              label="Profile name"
              maxlength={80}
              placeholder="Profile {draft.id}"
              value={draft.name}
              oninput={(name) => {
                if (draft) draft.name = name;
              }}
            />
          </Group>
        {/if}

        {#if showPreview}
          <Group>
            <Row
              as="button"
              type="button"
              active
              label="How priorities add up"
              help="A link's source, quality and keywords are added together. The highest total plays first."
              aria-expanded={guideOpen}
              aria-controls="priority-guide"
              onclick={() => (guideOpen = !guideOpen)}
            >
              <span class={["chevron", { open: guideOpen }]}
                ><ChevronDown size={18} strokeWidth={1.8} aria-hidden="true" /></span
              >
            </Row>
            {#if guideOpen}
              <div class="guide" id="priority-guide">
                <div class="preview-controls">
                  <label
                    >Source
                    <select bind:value={previewSource}>
                      <option value="">Any other source</option>
                      {#each names as name (name)}<option value={name}>{name}</option>{/each}
                    </select>
                  </label>
                  <label
                    >Quality
                    <select bind:value={previewQuality}>
                      {#each bestFirst as quality (quality.value)}<option value={quality.value}
                          >{quality.label}</option
                        >{/each}
                    </select>
                  </label>
                </div>
                <p class="result" aria-live="polite">
                  <span class="formula"
                    >{previewSourcePriority} + {previewQualityPriority} =
                    <b>{previewTotal}</b></span
                  >
                  {previewTotal < 0 && shown.hideNegativeSources
                    ? "Hidden, and skipped by auto-play."
                    : previewTotal >= 10
                      ? "10 or more starts auto-play right away."
                      : "Below 10, so auto-play waits for more links first."}
                </p>
                <p class="hint">
                  Keywords are added on top.{draft ? " This uses your unsaved changes." : ""}
                </p>
              </div>
            {/if}
          </Group>
        {/if}

        <div class="columns">
          <Group
            label="Sources"
            note="Sources that aren't listed count as 1. A name has to match the source's label exactly."
          >
            {#if names.length > 5 || search}
              <div class="tools">
                <div class="search">
                  <Search size={16} aria-hidden="true" />
                  <input
                    type="search"
                    aria-label="Find a source"
                    placeholder="Find a source"
                    bind:value={search}
                  />
                </div>
                {#if showFilter}
                  <div class="segmented" role="group" aria-label="Sources to show">
                    <button
                      type="button"
                      aria-pressed={filter === "custom"}
                      onclick={() => (filterChoice = "custom")}
                      >Changed <span>{customCount}</span></button
                    >
                    <button
                      type="button"
                      aria-pressed={filter === "all"}
                      onclick={() => (filterChoice = "all")}>All <span>{names.length}</span></button
                    >
                  </div>
                {/if}
              </div>
            {/if}
            {#each sourceRows as { name, custom }, i (name)}
              {#if i > 0 && !custom && sourceRows[i - 1].custom}
                <p class="divider">Not changed</p>
              {/if}
              {@const changed = sourceChanged(name)}
              {@render priority(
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
                      : "Changed"
                    : undefined,
                  action:
                    draft?.sourcePriorities[name] === undefined
                      ? undefined
                      : {
                          icon: "reset",
                          label: `Reset priority for ${name}`,
                          title: "Back to 1",
                          run: () => {
                            if (draft) delete draft.sourcePriorities[name];
                          },
                        },
                },
              )}
            {:else}
              {#if search}
                <Row label="No source matches">
                  <button type="button" class="btn" onclick={() => (search = "")}>Clear</button>
                </Row>
              {:else}
                <Row
                  label="Every source counts as 1"
                  help="Change one from an episode's list of sources, or add it here by name{draft
                    ? ''
                    : ' when editing'}."
                />
              {/if}
            {/each}
            {#if draft}
              {@render addForm("priority-source-name", "Add a source", "Exact name", addSource)}
            {/if}
          </Group>

          <div class="side">
            <Group label="Quality">
              {#each bestFirst as quality (quality.value)}
                {@const value = qualityValue(shown, quality.value, quality.priority)}
                {@const changed = qualityChanged(quality)}
                {@render priority(
                  quality.label,
                  value,
                  (next) => {
                    if (draft) draft.qualityPriorities[quality.value] = next;
                  },
                  {
                    changed,
                    muted: value === quality.priority,
                    note: changed
                      ? "Changed"
                      : value === quality.priority
                        ? undefined
                        : `Normally ${quality.priority}`,
                  },
                )}
              {/each}
            </Group>

            <Group
              label="Keywords"
              note="Added when a link's name or source contains the word, to tell links from one source apart. For example, x265 at 5 and REMUX at −5."
            >
              {#each Object.keys(shown.keywordPriorities ?? {}).sort() as keyword (keyword)}
                {@const changed = keywordChanged(keyword)}
                {@render priority(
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
                        : "Changed"
                      : undefined,
                    action: {
                      icon: "remove",
                      label: `Remove keyword ${keyword}`,
                      title: "Remove",
                      run: () => {
                        if (draft) delete draft.keywordPriorities[keyword];
                      },
                    },
                  },
                )}
              {:else}
                {#if !draft}<Row compact label="No keywords" />{/if}
              {/each}
              {#if draft}
                {@render addForm("priority-keyword", "Add a keyword", "x265, REMUX…", addKeyword)}
              {/if}
            </Group>
          </div>
        </div>

        <Group label="Hidden links" note="The stream that is playing always stays visible.">
          {#if draft}
            <SwitchRow
              label="Hide links that failed"
              help="Until you play something else."
              checked={draft.hideFailedSources}
              onchange={(on) => {
                if (draft) draft.hideFailedSources = on;
              }}
            />
            <SwitchRow
              label="Hide links below 0"
              help="Auto-play skips them too."
              checked={draft.hideNegativeSources}
              onchange={(on) => {
                if (draft) draft.hideNegativeSources = on;
              }}
            />
          {:else}
            <Row compact label="Hide links that failed"
              ><span class="score muted">{shown.hideFailedSources ? "On" : "Off"}</span></Row
            >
            <Row compact label="Hide links below 0"
              ><span class="score muted">{shown.hideNegativeSources ? "On" : "Off"}</span></Row
            >
          {/if}
        </Group>

        {#if draft}
          <Group>
            <Row
              label={resetBackup ? "Priorities were reset" : "Start over"}
              help={resetBackup
                ? "Nothing is saved until you save this profile."
                : "Puts every priority and hidden-link setting back to normal."}
            >
              {#if resetBackup}
                <button
                  class="btn"
                  type="button"
                  onclick={() => {
                    draft = resetBackup;
                    resetBackup = null;
                    announcement = "Reset undone.";
                  }}>Undo</button
                >
              {:else}
                <button class="btn" type="button" onclick={resetProfile}>Reset</button>
              {/if}
            </Row>
          </Group>
        {/if}
        <p class="sr-only" role="status">{announcement}</p>
      </fieldset>
      {#if draft}
        <div class="save-bar">
          {#if error}<p class="error" role="alert">Couldn't save: {error}</p>{/if}
          <span class={["save-status", { pending: changeCount > 0 }]} role="status"
            >{saving
              ? "Saving…"
              : changeCount
                ? `${changeCount} unsaved ${changeCount === 1 ? "change" : "changes"}`
                : "No changes yet"}</span
          >
          <button class="btn" type="button" disabled={saving} onclick={cancel}
            >{changeCount ? "Discard" : "Cancel"}</button
          >
          <button class="btn primary" type="submit" disabled={saving || !changeCount}>Save</button>
        </div>
      {/if}
    </form>
  {/if}
  {#if error && !draft}<p class="error" role="alert">Couldn't save: {error}</p>{/if}
</div>

<style>
  .profiles {
    display: grid;
    gap: 24px;
    min-width: 0;
    container-type: inline-size;
  }
  /* On a sheet, cards sit one step above it. */
  .in-sources {
    --row: var(--surface-2);
    --row-hover: var(--surface-3);
    gap: 16px;
  }
  fieldset {
    display: grid;
    gap: 24px;
    min-width: 0;
    margin: 0;
    padding: 0;
    border: 0;
  }
  /* A card of one row: the choice, and the button that edits it. */
  .picker {
    display: flex;
    align-items: stretch;
    overflow: clip;
    border-radius: var(--radius-card);
    background: var(--row, var(--surface));
  }
  .picker > :global(.row) {
    border-start-start-radius: var(--radius-card);
    border-end-start-radius: var(--radius-card);
  }
  .picker .icon-button {
    width: 56px;
    border-radius: 0 var(--radius-card) var(--radius-card) 0;
  }
  .columns {
    display: grid;
    grid-template-columns: minmax(0, 1fr);
    gap: 24px;
    align-items: start;
  }
  .side {
    display: grid;
    gap: 24px;
    min-width: 0;
  }
  @container (min-width: 640px) {
    .columns {
      grid-template-columns: repeat(2, minmax(0, 1fr));
      gap: 24px 20px;
    }
  }
  .chevron {
    display: grid;
    color: var(--muted);
    transition: transform 150ms ease;
  }
  .chevron.open {
    transform: rotate(180deg);
  }
  .guide,
  .tools,
  .add {
    padding: 14px 16px;
  }
  .guide {
    display: grid;
    gap: 12px;
  }
  .preview-controls {
    display: flex;
    flex-wrap: wrap;
    gap: 12px;
  }
  .preview-controls label {
    display: grid;
    flex: 1 1 180px;
    gap: 6px;
    min-width: 0;
    color: var(--muted);
    font-size: var(--fs-body-sm);
  }
  .result {
    display: flex;
    flex-wrap: wrap;
    align-items: baseline;
    gap: 4px 12px;
    margin: 0;
    font-size: var(--fs-body);
  }
  .formula {
    color: var(--muted);
    font-size: var(--fs-body-lg);
    font-variant-numeric: tabular-nums;
  }
  .formula b {
    color: var(--accent);
    font-size: var(--fs-title);
    font-weight: 600;
  }
  .hint {
    margin: 0;
    color: var(--muted);
    font-size: var(--fs-body-sm);
  }
  .tools {
    display: flex;
    flex-wrap: wrap;
    gap: 8px;
  }
  .search {
    position: relative;
    flex: 1 1 160px;
    min-width: 0;
    color: var(--muted);
  }
  .search > :global(svg) {
    position: absolute;
    top: 14px;
    left: 12px;
    pointer-events: none;
  }
  .search input {
    width: 100%;
    min-height: 44px;
    padding-left: 36px;
  }
  .segmented {
    display: flex;
    gap: 2px;
    padding: 2px;
    border: 1px solid var(--line);
    border-radius: var(--radius-control);
    background: var(--surface-2);
  }
  .segmented button {
    display: inline-flex;
    align-items: center;
    gap: 6px;
    min-height: 40px;
    padding: 0 12px;
    border-radius: var(--radius-sm);
    color: var(--muted);
    font-size: var(--fs-body-sm);
    font-weight: 500;
    transition:
      background-color 150ms,
      color 150ms;
  }
  .segmented button:hover:not([aria-pressed="true"]) {
    background: var(--surface-3);
    color: var(--text);
  }
  .segmented button[aria-pressed="true"] {
    background: var(--accent-soft);
    color: var(--accent);
  }
  .segmented span {
    font-size: var(--fs-sm);
    font-variant-numeric: tabular-nums;
  }
  .divider {
    margin: 0;
    padding: 12px 16px 6px;
    color: var(--muted);
    font-size: var(--fs-body-sm);
  }
  .score {
    min-width: 32px;
    font-size: var(--fs-body-app);
    font-weight: 600;
    font-variant-numeric: tabular-nums;
    text-align: right;
  }
  .score.muted {
    color: var(--muted);
    font-weight: 400;
  }
  .score.negative {
    color: var(--danger);
  }
  .pending {
    color: var(--warning);
  }
  .stepper {
    display: flex;
    flex: none;
    align-items: center;
    border: 1px solid var(--line);
    border-radius: var(--radius-control);
    background: var(--surface-2);
    transition: border-color 150ms;
  }
  .in-sources .stepper {
    background: var(--surface);
  }
  .profiles :global(.changed .stepper) {
    border-color: var(--warning);
  }
  .stepper button,
  .icon-button {
    display: grid;
    flex: none;
    place-items: center;
    width: 44px;
    height: 44px;
    border-radius: var(--radius-sm);
    color: var(--muted);
  }
  .icon-button:focus-visible {
    outline-offset: -2px;
  }
  .picker .icon-button {
    height: auto;
  }
  .stepper button:hover:not(:disabled),
  .icon-button:hover:not(:disabled) {
    background: var(--surface-3);
    color: var(--text);
  }
  .stepper button:disabled,
  .icon-button:disabled {
    opacity: 0.4;
    cursor: not-allowed;
  }
  .stepper input {
    width: 44px;
    min-width: 0;
    height: 44px;
    padding: 0;
    border: 0;
    border-radius: 0;
    background: none;
    font-variant-numeric: tabular-nums;
    text-align: center;
    appearance: textfield;
    -moz-appearance: textfield;
  }
  .stepper input::-webkit-inner-spin-button,
  .stepper input::-webkit-outer-spin-button {
    margin: 0;
    -webkit-appearance: none;
  }
  .stepper input:focus-visible {
    outline-offset: -2px;
  }
  .icon-slot {
    flex: none;
    width: 44px;
  }
  .icon-button,
  .icon-slot {
    margin-inline: -12px -10px;
  }
  .picker .icon-button {
    margin: 0;
  }
  .add {
    display: grid;
    gap: 8px;
  }
  .add label {
    font-size: var(--fs-body);
    font-weight: 500;
  }
  .field {
    display: flex;
    gap: 8px;
  }
  .field input {
    flex: 1;
    width: 0;
    min-height: 44px;
  }
  .save-bar {
    position: sticky;
    bottom: calc(var(--nav-h) + var(--safe-b) + 12px);
    z-index: 5;
    display: flex;
    flex-wrap: wrap;
    align-items: center;
    gap: 10px;
    margin-top: 24px;
    padding: 12px 12px 12px 16px;
    border: 1px solid var(--line);
    border-radius: var(--radius);
    background: var(--surface-2);
    box-shadow: 0 8px 24px rgb(0 0 0 / 0.35);
  }
  :global(.shell.with-bar) .save-bar {
    bottom: calc(var(--nav-h) + var(--bar-h) + var(--safe-b) + 12px);
  }
  @media (min-width: 900px) {
    .save-bar {
      bottom: 16px;
    }
    :global(.shell.with-bar) .save-bar {
      bottom: calc(var(--bar-h) + 16px);
    }
  }
  .profiles.in-sources .save-bar {
    bottom: 8px;
    gap: 8px;
    padding: 8px 8px 8px 12px;
    background: var(--surface-3);
  }
  .save-status {
    flex: 1;
    color: var(--muted);
    font-size: var(--fs-body);
    font-variant-numeric: tabular-nums;
  }
  .save-status.pending {
    color: var(--text);
  }
  .error {
    flex-basis: 100%;
    margin: 0;
    color: var(--danger);
    font-size: var(--fs-body-sm);
    overflow-wrap: anywhere;
  }
  @media (prefers-reduced-motion: reduce) {
    .chevron,
    .stepper,
    .segmented button {
      transition: none;
    }
  }
</style>
