<script lang="ts">
  import { ChevronDown, Minus, Pencil, Plus, RotateCcw, Search, X } from "@lucide/svelte";
  import { useQueryClient } from "@tanstack/svelte-query";
  import { tick, untrack } from "svelte";
  import { api } from "../api";
  import { AUTO_PLAY_PRIORITY, autoPlayPriority } from "../player/rules";
  import { DOWNLOADED_SOURCE, QUALITIES } from "../ranking";
  import {
    entriesOf,
    isUsualProfile,
    MAX_PROFILES,
    newProfile,
    rebaseProfile,
    setSourcePriority,
    sourceProfileChanges,
    USUAL_SOURCE,
  } from "../settings/profile";
  import { toasts } from "../toast.svelte";
  import type { Settings, SourceProfile } from "../types";
  import ConfirmDialog from "./ConfirmDialog.svelte";
  import PriorityTable from "./settings/PriorityTable.svelte";
  import Group from "./settings/ui/Group.svelte";
  import Row from "./settings/ui/Row.svelte";
  import SelectRow from "./settings/ui/SelectRow.svelte";
  import SwitchRow from "./settings/ui/SwitchRow.svelte";
  import TextRow from "./settings/ui/TextRow.svelte";

  let {
    settings,
    knownSources = [],
    inSheet = false,
    draft = $bindable(null),
    base = $bindable(null),
  }: {
    settings: Settings;
    knownSources?: string[];
    /** Above a list of links: only the choice of profile shows until its priorities are asked for. */
    inSheet?: boolean;
    /** The edits so far; null while nothing differs. Bind it, and [base], to keep them when this component goes away. */
    draft?: SourceProfile | null;
    /** The saved profile the edits started from. */
    base?: SourceProfile | null;
  } = $props();
  const client = useQueryClient();
  /** The saved profile on screen: the one being edited, even if another device has switched profiles since. */
  const active = $derived(
    settings.source_profiles.find((p) => p.id === (draft?.id ?? settings.source_profile)),
  );
  const shown = $derived(draft ?? active);
  const changeCount = $derived(draft && base ? sourceProfileChanges(draft, base) : 0);
  const profiles = $derived(settings.source_profiles.map((p) => ({ value: p.id, label: p.name })));
  const otherProfiles = $derived(settings.source_profiles.filter((p) => p.id !== shown?.id));
  /** Counted up to put the list of profiles to copy from back to its first line. */
  let copies = $state(0);
  let root = $state<HTMLElement>();
  let opened = $state(false);
  let saving = $state(false);
  let error = $state<string | null>(null);
  let announcement = $state("");
  /** The profile as it was before all of it was replaced, by a reset or by the entries of the profile named [from]. */
  let backup = $state<{ profile: SourceProfile; from?: string } | null>(null);
  let deleting = $state(false);

  let query = $state("");
  let keywordText = $state("");
  /** Sources typed in here. They stay at the top, and aren't a change until their number is one. */
  let addedNames = $state<string[]>([]);
  let othersOpen = $state(false);
  let form = $state<HTMLFormElement>();
  let columns = $state<HTMLElement>();
  let table = $state<HTMLElement>();
  /** The table's height, which it keeps while the profile is edited even if it has fewer rows then. */
  let held = $state(0);

  const names = $derived([
    ...new Set([
      // A downloaded copy comes first whatever its number.
      ...knownSources.filter((name) => name !== DOWNLOADED_SOURCE),
      ...addedNames,
      ...settings.source_profiles.flatMap((profile) => Object.keys(profile.sourcePriorities)),
      ...Object.keys(shown?.sourcePriorities ?? {}),
    ]),
  ]);
  const wanted = $derived(query.trim());
  const matches = $derived(
    names.filter((name) => name.toLowerCase().includes(wanted.toLowerCase())),
  );
  /**
   * The profile's own sources, best first. Which list a source is in and its place there follow the saved profile, not
   * the edits, so that a row never moves away while its number is stepped.
   */
  const own = $derived.by(() => {
    const rank = (name: string) => active?.sourcePriorities[name] ?? Infinity;
    return matches
      .filter((name) => active?.sourcePriorities[name] !== undefined || addedNames.includes(name))
      .sort((a, b) => (rank(a) === rank(b) ? a.localeCompare(b) : rank(b) - rank(a)));
  });
  const others = $derived(
    matches.filter((name) => !own.includes(name)).sort((a, b) => a.localeCompare(b)),
  );
  /** Folded away, except what was edited and what is looked for. One or two aren't worth a button. */
  const shownOthers = $derived(
    wanted || othersOpen || others.length <= 2
      ? others
      : others.filter((name) => shown?.sourcePriorities[name] !== undefined),
  );
  const canAdd = $derived(!!wanted && !names.includes(wanted));

  /** Links that don't say their quality come last. */
  const bestFirst = [...QUALITIES].reverse();
  const wasReset = $derived(!!backup && backup.from === undefined);
  /** What is ranked by the profile [id] now, and by which one once it is gone. */
  function fallback(id: number) {
    const uses = [
      settings.source_profile === id && "Playback",
      settings.download_source_profile === id && "Downloads",
    ].filter(Boolean);
    if (!uses.length) return "";
    const next = settings.source_profiles.find((p) => p.id !== id)?.name;
    const [what, verb] =
      uses.length > 1
        ? ["Playback and downloads", "switch"]
        : [uses[0], uses[0] === "Playback" ? "switches" : "switch"];
    return `${what} ${verb} to ${next}.`;
  }
  const keywords = $derived(
    Object.keys(shown?.keywordPriorities ?? {}).sort((a, b) => a.localeCompare(b)),
  );
  const MAX_KEYWORDS = 50;
  const minus = (n: number) => String(n).replace("-", "−");
  /** What a value was before it was edited, if it was. */
  const before = (value: number | undefined, saved: number | undefined) =>
    value === saved ? undefined : saved === undefined ? "New" : `Was ${minus(saved)}`;

  // The profile can change elsewhere while it is edited here: keep these edits and take the rest.
  $effect(() => {
    const saved = active && $state.snapshot(active);
    if (!saved) return;
    untrack(() => {
      if (!draft || !base || !sourceProfileChanges(saved, base)) return;
      const from = $state.snapshot(base);
      const rebased = rebaseProfile($state.snapshot(draft), from, saved);
      if (backup) backup.profile = rebaseProfile($state.snapshot(backup.profile), from, saved);
      base = saved;
      draft = sourceProfileChanges(rebased, saved) ? rebased : null;
    });
  });

  /** Edits the profile. Edits that come to nothing are none. */
  function edit(change: (draft: SourceProfile, base: SourceProfile) => void) {
    if (!active) return;
    const top = columns?.getBoundingClientRect().top;
    held = Math.max(draft ? held : 0, table?.offsetHeight ?? 0);
    const from = (draft && base) ?? $state.snapshot(active);
    const edited = structuredClone($state.snapshot(draft ?? active));
    edited.keywordPriorities ??= {};
    change(edited, from);
    backup = null;
    error = null;
    base = from;
    draft = sourceProfileChanges(edited, from) ? edited : null;
    void tick().then(() => {
      // What is above can have grown by a row: scroll along, so that the button in use stays under the pointer.
      const moved = columns && top !== undefined ? columns.getBoundingClientRect().top - top : 0;
      if (moved) window.scrollBy({ top: moved, behavior: "instant" });
    });
  }

  /** Puts the entries of [source] in the place of the profile's own. */
  function replaceEntries(source: SourceProfile, from?: string) {
    if (!shown) return;
    const before = $state.snapshot(shown);
    edit((d) => Object.assign(d, entriesOf(source)));
    held = 0;
    backup = { profile: before, from };
  }

  function resetProfile() {
    replaceEntries(newProfile([]));
    announcement = "Priorities and hidden links reset. Save to apply, or undo the reset.";
  }

  function copyFrom(id: number) {
    const source = $state.snapshot(otherProfiles.find((p) => p.id === id));
    if (!source || !shown) return;
    if (!sourceProfileChanges({ ...shown, ...entriesOf(source) }, shown)) {
      copies++;
      toasts.show(`Already the same as ${source.name}`);
      return;
    }
    replaceEntries(source, source.name);
    announcement = `Copied from ${source.name}. Save to apply, or undo the copy.`;
    void tick().then(() => root?.querySelector<HTMLElement>("[data-undo-copy]")?.focus());
  }

  function undoReplace() {
    const before = $state.snapshot(backup);
    if (!before) return;
    edit((d) => Object.assign(d, { name: before.profile.name, ...entriesOf(before.profile) }));
    announcement = before.from === undefined ? "Reset undone." : "Copy undone.";
    if (before.from !== undefined) void leaveBar();
  }

  /** Adds a profile and switches to it, as the active one is the one that is edited. */
  async function addProfile() {
    let name = "";
    const added = await save(async () => {
      const { source_profiles } = await api.settings();
      const profile = newProfile(source_profiles);
      name = profile.name;
      return { source_profiles: [...source_profiles, profile], source_profile: profile.id };
    });
    if (!added) return;
    toasts.show(`${name} added`);
    await leaveBar();
  }

  /** The server goes on with the first profile where this one was chosen. */
  async function deleteProfile() {
    if (!active) return;
    const { id, name } = active;
    const deleted = await save(async () => {
      const { source_profiles } = await api.settings();
      return { source_profiles: source_profiles.filter((p) => p.id !== id) };
    });
    deleting = false;
    if (!deleted) return;
    toasts.show(`${name} deleted`);
    await leaveBar();
  }

  /** Goes on to the number of what was just added, ready to be typed over. */
  async function focusValue(label: string) {
    await tick();
    const inputs = form?.querySelectorAll<HTMLInputElement>(".stepper input") ?? [];
    [...inputs].find((input) => input.dataset.for === label)?.focus();
  }

  function goToSource(name: string) {
    if (!own.includes(name)) othersOpen = true;
    query = "";
    void focusValue(name);
  }

  function addSource() {
    const name = wanted;
    addedNames = [...addedNames, name];
    announcement = `Added ${name}. It counts as ${USUAL_SOURCE} until you change it.`;
    goToSource(name);
  }

  /** Enter goes to the first source found, so that a name needn't be typed out, and adds one only if there is none. */
  function findSource() {
    const found = names.includes(wanted) ? wanted : [...own, ...others][0];
    if (!wanted) return;
    if (found) goToSource(found);
    else addSource();
  }

  function addKeyword() {
    const word = keywordText.trim();
    if (!word) return;
    const existing = keywords.find((k) => k.toLowerCase() === word.toLowerCase());
    if (existing) announcement = `${existing} is already in this profile.`;
    else {
      edit((d) => (d.keywordPriorities[word] = 1));
      announcement = `Added ${word} with priority 1.`;
    }
    keywordText = "";
    void focusValue(existing ?? word);
  }

  async function save(patch: () => Partial<Settings> | Promise<Partial<Settings>>) {
    saving = true;
    error = null;
    try {
      client.setQueryData(["settings"], await api.saveSettings(await patch()));
      forget();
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
    const from = $state.snapshot(base);
    const saved = await save(async () => {
      // The whole list is sent, so start from what the server has now: an old copy would undo changes made elsewhere.
      const { source_profiles } = await api.settings();
      if (!source_profiles.some((p) => p.id === edited.id))
        throw new Error("this profile was deleted on another device.");
      return {
        source_profiles: source_profiles.map((p) =>
          p.id === edited.id ? rebaseProfile(edited, from, p) : p,
        ),
      };
    });
    if (!saved) return;
    toasts.show(`${edited.name} saved`);
    await leaveBar();
  }

  /** The save bar goes, and the focus with it: to the form, not a field, which would open a phone's keyboard. */
  async function leaveBar() {
    await tick();
    form?.focus({ preventScroll: true });
  }

  function discard() {
    forget();
    void leaveBar();
  }

  function forget() {
    draft = null;
    error = null;
    announcement = "";
    backup = null;
    addedNames = [];
  }

  const onEnter = (add: () => void) => (event: KeyboardEvent) => {
    if (event.key !== "Enter") return;
    // Adds the entry instead of submitting the whole profile.
    event.preventDefault();
    add();
  };
</script>

{#snippet priority(
  label: string,
  value: number,
  update: (value: number) => void,
  opts: {
    /** What it was, when it was edited. */
    was?: string;
    note?: string;
    /** It has its usual value. */
    usual?: boolean;
    action?: { icon: "reset" | "remove"; label: string; title: string; run: () => void };
    /** What the number is, for screen readers. */
    spoken?: string;
  },
)}
  {@const spoken = opts.spoken ?? `priority for ${label}`}
  <Row {label} compact help={opts.was || opts.note ? note : undefined}>
    <span class={["stepper", { usual: opts.usual, negative: value < 0 }]}>
      <button
        type="button"
        aria-label="Lower {spoken}"
        disabled={value <= -1000}
        onclick={() => update(Math.max(-1000, value - 1))}
        ><Minus size={16} aria-hidden="true" /></button
      >
      <input
        type="number"
        min="-1000"
        max="1000"
        step="1"
        required
        data-for={label}
        aria-label={spoken[0].toUpperCase() + spoken.slice(1)}
        {value}
        onfocus={(event) => event.currentTarget.select()}
        oninput={(event) => {
          if (event.currentTarget.validity.valid) update(Number(event.currentTarget.value));
        }}
        onblur={(event) => {
          // Left empty or out of range: back to the number that counts.
          if (!event.currentTarget.validity.valid) event.currentTarget.value = String(value);
        }}
      />
      <button
        type="button"
        aria-label="Raise {spoken}"
        disabled={value >= 1000}
        onclick={() => update(Math.min(1000, value + 1))}
        ><Plus size={16} aria-hidden="true" /></button
      >
    </span>
    {#if opts.action}
      <button
        class="icon-button"
        type="button"
        aria-label={opts.action.label}
        title={opts.action.title}
        onclick={opts.action.run}
      >
        {#if opts.action.icon === "reset"}<RotateCcw size={16} aria-hidden="true" />{:else}<X
            size={17}
            aria-hidden="true"
          />{/if}
      </button>
    {:else}
      <!-- Keeps the numbers of all rows in line. -->
      <span class="icon-slot" aria-hidden="true"></span>
    {/if}
  </Row>
  {#snippet note()}<span class={{ pending: opts.was }}>{opts.was ?? opts.note}</span>{/snippet}
{/snippet}

{#snippet source(name: string)}
  {@const value = shown?.sourcePriorities[name]}
  {@render priority(
    name,
    value ?? USUAL_SOURCE,
    (next) => edit((d, from) => setSourcePriority(d, from, name, next)),
    {
      was: before(value, active?.sourcePriorities[name]),
      usual: value === undefined,
      action:
        value === undefined
          ? undefined
          : {
              icon: "reset",
              label: `Reset priority for ${name}`,
              title: `Back to ${USUAL_SOURCE}`,
              run: () => edit((d) => delete d.sourcePriorities[name]),
            },
    },
  )}
{/snippet}

<!-- What a new profile starts with. -->
{#snippet manage()}
  {#if backup?.from !== undefined}
    <Row label="Copied from {backup.from}" help="Nothing is saved until you save this profile.">
      <button class="btn" type="button" data-undo-copy disabled={saving} onclick={undoReplace}
        >Undo</button
      >
    </Row>
  {:else if otherProfiles.length}
    {#key copies}
      <SelectRow
        label="Copy from another profile"
        help="Replaces everything in this profile but its name."
        value={0}
        options={[
          { value: 0, label: "Choose", disabled: true },
          ...otherProfiles.map((p) => ({ value: p.id, label: p.name })),
        ]}
        disabled={saving || !active}
        onchange={copyFrom}
      />
    {/key}
  {/if}
  {#if settings.source_profiles.length < MAX_PROFILES}
    <Row
      as="button"
      type="button"
      active
      label="Add a profile"
      disabled={saving || changeCount > 0}
      onclick={addProfile}><span class="chevron"><Plus size={18} aria-hidden="true" /></span></Row
    >
  {/if}
{/snippet}

<div bind:this={root} class={["profiles", { "in-sheet": inSheet }]}>
  {#if inSheet}
    <!-- One row, so the links stay in view. -->
    <div class="picker">
      <SelectRow
        label="Source profile"
        value={shown?.id ?? settings.source_profile}
        options={profiles}
        disabled={saving || changeCount > 0}
        onchange={(source_profile) => save(() => ({ source_profile }))}
      />
      <button
        class="icon-button"
        aria-label="Priorities of {active?.name ?? 'this profile'}"
        aria-expanded={opened}
        title={opened ? "Close" : "Edit priorities"}
        onclick={() => (opened = !opened)}
        disabled={saving || !active || changeCount > 0}
        >{#if opened}<X size={18} aria-hidden="true" />{:else}<Pencil
            size={18}
            aria-hidden="true"
          />{/if}</button
      >
    </div>
  {:else}
    <Group
      note="Auto-play, fallback and the source pickers use this profile. Switching keeps the current stream playing."
    >
      <SelectRow
        label="Active profile"
        help={changeCount ? "Save or discard your changes to switch." : undefined}
        value={shown?.id ?? settings.source_profile}
        options={profiles}
        disabled={saving || changeCount > 0}
        onchange={(source_profile) => save(() => ({ source_profile }))}
      />
      {@render manage()}
    </Group>
  {/if}

  {#if shown && (!inSheet || opened)}
    <form
      bind:this={form}
      tabindex="-1"
      aria-label="Priorities of {shown.name}"
      onsubmit={saveProfile}
    >
      <fieldset disabled={saving}>
        {#if inSheet}
          <Group>{@render manage()}</Group>
        {:else}
          <Group
            label="What plays first"
            note="A link's source and quality are added together, and its keywords on top. The highest total plays first."
          >
            <div bind:this={table} style:min-height={draft ? `${held}px` : undefined}>
              <PriorityTable
                profile={shown}
                autoplay={settings.autoplay_best}
                onfold={() => (held = 0)}
              />
            </div>
          </Group>
        {/if}

        <Group
          note={settings.autoplay_best
            ? "The first link to reach this total plays right away. If none does, the best one plays once all links are in."
            : "Has no effect while playing the best link automatically is off."}
        >
          {@const startsAt = autoPlayPriority(shown)}
          {@const usual = startsAt === AUTO_PLAY_PRIORITY}
          {@render priority(
            "Auto-play score",
            startsAt,
            (next) => edit((d) => (d.autoPlayPriority = next)),
            {
              was: before(startsAt, active && autoPlayPriority(active)),
              note: usual ? undefined : `Normally ${AUTO_PLAY_PRIORITY}`,
              usual,
              spoken: "auto-play score",
              action: usual
                ? undefined
                : {
                    icon: "reset",
                    label: "Reset auto-play score",
                    title: `Back to ${AUTO_PLAY_PRIORITY}`,
                    run: () => edit((d) => (d.autoPlayPriority = AUTO_PLAY_PRIORITY)),
                  },
            },
          )}
        </Group>

        <div class="columns" bind:this={columns}>
          <Group label="Sources" note="Sources that aren't listed count as {USUAL_SOURCE}.">
            <div class="add">
              <div class="search">
                <Search size={16} aria-hidden="true" />
                <input
                  type="search"
                  aria-label="Find or add a source"
                  placeholder="Find or add a source"
                  maxlength="200"
                  autocomplete="off"
                  spellcheck="false"
                  enterkeyhint="done"
                  bind:value={query}
                  onkeydown={onEnter(findSource)}
                />
              </div>
            </div>
            {#each own as name (name)}{@render source(name)}{/each}
            {#if !own.length && !wanted}
              <Row
                label="Every source counts as {USUAL_SOURCE}"
                help="Add the ones you prefer or want to avoid."
              />
            {/if}
            {#if others.length > 2 && !wanted}
              <Row
                as="button"
                type="button"
                active
                compact
                label="{others.length} other sources"
                aria-expanded={othersOpen}
                onclick={() => (othersOpen = !othersOpen)}
              >
                <span class={["chevron", { open: othersOpen }]}
                  ><ChevronDown size={18} strokeWidth={1.8} aria-hidden="true" /></span
                >
              </Row>
            {/if}
            {#each shownOthers as name (name)}{@render source(name)}{/each}
            {#if canAdd}
              <Row
                as="button"
                type="button"
                active
                label="Add “{wanted}”"
                help="Has to match the name in an episode's list of sources exactly."
                onclick={addSource}
                ><span class="chevron"><Plus size={18} aria-hidden="true" /></span></Row
              >
            {/if}
          </Group>

          <div class="side">
            <Group label="Quality">
              {#each bestFirst as { value: quality, label, priority: usual } (quality)}
                {@const value = shown.qualityPriorities[quality] ?? usual}
                {@render priority(
                  label,
                  value,
                  (next) => edit((d) => (d.qualityPriorities[quality] = next)),
                  {
                    was: before(value, active?.qualityPriorities[quality] ?? usual),
                    note: value === usual ? undefined : `Normally ${minus(usual)}`,
                    usual: value === usual,
                    action:
                      value === usual
                        ? undefined
                        : {
                            icon: "reset",
                            label: `Reset priority for ${label}`,
                            title: `Back to ${minus(usual)}`,
                            run: () => edit((d) => delete d.qualityPriorities[quality]),
                          },
                  },
                )}
              {/each}
            </Group>

            <Group
              label="Keywords"
              note="Added when a link's name or source contains the word, to tell links from one source apart. For example, x265 at 5 and REMUX at −5."
            >
              {#each keywords as keyword (keyword)}
                {@const value = shown.keywordPriorities[keyword]}
                {@render priority(
                  keyword,
                  value,
                  (next) => edit((d) => (d.keywordPriorities[keyword] = next)),
                  {
                    was: before(value, active?.keywordPriorities?.[keyword]),
                    action: {
                      icon: "remove",
                      label: `Remove keyword ${keyword}`,
                      title: "Remove",
                      run: () => edit((d) => delete d.keywordPriorities[keyword]),
                    },
                  },
                )}
              {/each}
              {#if keywords.length < MAX_KEYWORDS}
                <div class="add field">
                  <input
                    aria-label="Add a keyword"
                    placeholder="Add a keyword"
                    maxlength="100"
                    autocomplete="off"
                    spellcheck="false"
                    enterkeyhint="done"
                    bind:value={keywordText}
                    onkeydown={onEnter(addKeyword)}
                  />
                  <button
                    type="button"
                    class="btn"
                    disabled={!keywordText.trim()}
                    onclick={addKeyword}>Add</button
                  >
                </div>
              {/if}
            </Group>
          </div>
        </div>

        <Group label="Hidden links" note="The stream that is playing always stays visible.">
          <SwitchRow
            label="Hide links that failed"
            help="Until you play something else."
            checked={shown.hideFailedSources}
            onchange={(on) => edit((d) => (d.hideFailedSources = on))}
          />
          <SwitchRow
            label="Hide links below 0"
            help="Auto-play skips them too."
            checked={shown.hideNegativeSources}
            onchange={(on) => edit((d) => (d.hideNegativeSources = on))}
          />
        </Group>

        <Group label="This profile">
          <TextRow
            label="Name"
            maxlength={80}
            placeholder="Profile {shown.id}"
            value={shown.name}
            oninput={(name) => edit((d) => (d.name = name))}
          />
          <Row
            label={wasReset ? "Priorities were reset" : "Start over"}
            help={wasReset
              ? "Nothing is saved until you save this profile."
              : "Puts every priority and hidden-link setting back to normal."}
          >
            {#if wasReset}
              <button class="btn" type="button" onclick={undoReplace}>Undo</button>
            {:else}
              <button
                class="btn"
                type="button"
                disabled={isUsualProfile(shown)}
                onclick={resetProfile}>Reset</button
              >
            {/if}
          </Row>
          {#if otherProfiles.length && active}
            <Row
              as="button"
              type="button"
              active
              tone="danger"
              label="Delete this profile"
              onclick={() => (deleting = true)}
            />
          {/if}
        </Group>
      </fieldset>
      {#if changeCount}
        <div class="save-bar">
          {#if error}<p class="error" role="alert">Couldn't save: {error}</p>{/if}
          <span class="save-status" role="status"
            >{saving
              ? "Saving…"
              : `${changeCount} unsaved ${changeCount === 1 ? "change" : "changes"}`}</span
          >
          <button class="btn" type="button" disabled={saving} onclick={discard}>Discard</button>
          <button class="btn primary" type="submit" disabled={saving}>Save</button>
        </div>
      {/if}
      <p class="sr-only" role="status">{announcement}</p>
    </form>
  {/if}
  {#if error && !changeCount}<p class="error" role="alert">Couldn't save: {error}</p>{/if}
</div>

{#if deleting && active}
  <ConfirmDialog
    title="Delete {active.name}?"
    confirm="Delete"
    busyLabel="Deleting…"
    busy={saving}
    onconfirm={deleteProfile}
    oncancel={() => (deleting = false)}
  >
    <p>
      Its priorities are lost on every device{changeCount
        ? ", and so are your unsaved changes"
        : ""}.
      {fallback(active.id)}
    </p>
  </ConfirmDialog>
{/if}

<style>
  .profiles {
    display: grid;
    gap: 24px;
    min-width: 0;
    container-type: inline-size;
    /* Under a stepper in use. */
    --field: var(--surface-2);
  }
  /* The page scrolls along by itself while a profile is edited. */
  :global(html:has(.profiles:not(.in-sheet))) {
    overflow-anchor: none;
  }
  /* On a sheet, cards sit one step above it. */
  .in-sheet {
    --field: var(--surface-3);
    --row: var(--surface-2);
    --row-hover: var(--surface-3);
    gap: 16px;
  }
  form {
    outline: none;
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
  .add {
    padding: 14px 16px;
  }
  .search {
    position: relative;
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
  .pending {
    color: var(--warning);
  }
  /* Bare until it is used: a frame around each would be all there is to see. */
  .stepper {
    display: flex;
    flex: none;
    align-items: center;
    border-radius: var(--radius-control);
    transition: background-color 150ms;
  }
  .stepper:focus-within {
    background: var(--field);
  }
  @media (hover: hover) {
    .profiles :global(.row:hover .stepper) {
      background: var(--field);
    }
  }
  .stepper button,
  .icon-button {
    display: grid;
    flex: none;
    place-items: center;
    width: 44px;
    height: 44px;
    border-radius: var(--radius-control);
    color: var(--muted);
  }
  .stepper button:focus-visible,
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
    border-radius: var(--radius-sm);
    background: none;
    font-weight: 600;
    font-variant-numeric: tabular-nums;
    text-align: center;
    appearance: textfield;
    -moz-appearance: textfield;
  }
  .usual input {
    color: var(--muted);
    font-weight: 400;
  }
  .negative input {
    color: var(--danger);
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
    border-radius: var(--radius-card);
    background: var(--surface-2);
    box-shadow: 0 8px 24px rgb(0 0 0 / 0.35);
    animation: rise 200ms cubic-bezier(0.16, 1, 0.3, 1);
  }
  @keyframes rise {
    from {
      opacity: 0;
      transform: translateY(12px);
    }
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
  .profiles.in-sheet .save-bar {
    bottom: 8px;
    gap: 8px;
    padding: 8px 8px 8px 12px;
    background: var(--surface-3);
  }
  .save-status {
    flex: 1;
    font-size: var(--fs-body);
    font-variant-numeric: tabular-nums;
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
    .stepper {
      transition: none;
    }
    .save-bar {
      animation: none;
    }
  }
</style>
