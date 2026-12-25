<script lang="ts">
  import { api } from "../api";
  import { toasts } from "../toast.svelte";
  import type { PrefEntry, SettingField } from "../types";
  import { ChevronDown, Plus } from "@lucide/svelte";

  // The plugin's declared settings (its schema) as labelled fields, then every other key in its preference files under
  // "Raw settings". Keys appear once the plugin has read them, or can be added by hand (the Android settings dialogs
  // aren't available on the desktop).
  // `id` addresses the plugin in the API; `name` is what the user sees.
  let { id, name, schema = [] }: { id: string; name: string; schema?: SettingField[] } = $props();
  let files = $state<Record<string, PrefEntry[]> | null>(null);
  /** What the server has, to tell whether there is anything to save. */
  let stored = $state("");
  let failed = $state(false);
  let saving = $state(false);
  let revealed = $state<string[]>([]);

  const prefType = (f: SettingField) =>
    f.type === "boolean" ? "boolean" : f.type === "int" ? "int" : "string";
  const fieldId = (f: SettingField) => `${f.file}/${f.key}`;

  /** Every schema field gets an entry to bind to, even before the plugin has read or saved it. */
  function withSchema(loaded: Record<string, PrefEntry[]>) {
    for (const f of schema) {
      const file = f.file ?? Object.keys(loaded)[0] ?? name;
      loaded[file] ??= [];
      if (!loaded[file].some((e) => e.key === f.key))
        loaded[file].push({ key: f.key, type: prefType(f), value: null, default: f.default });
    }
    return loaded;
  }

  function load(loaded: Record<string, PrefEntry[]>) {
    files = withSchema(loaded);
    stored = JSON.stringify($state.snapshot(files));
  }
  function fetchSettings() {
    failed = false;
    api
      .pluginSettings(id)
      .then((r) => load(r.files))
      .catch(() => (failed = true));
  }
  $effect(fetchSettings);

  const changed = $derived(files !== null && JSON.stringify($state.snapshot(files)) !== stored);

  function entry(f: SettingField) {
    return files?.[f.file ?? ""]?.find((e) => e.key === f.key);
  }

  function setValue(f: SettingField, v: string | null) {
    const e = entry(f);
    if (e) e.value = v;
  }

  const declared = $derived(new Set(schema.map(fieldId)));

  /** Keys the schema doesn't describe, by file, with their place in it. */
  const raw = $derived(
    Object.entries(files ?? {}).map(([file, entries]) => ({
      file,
      entries: entries
        .map((entry, index) => ({ entry, index }))
        .filter(({ entry }) => !declared.has(`${file}/${entry.key}`)),
    })),
  );

  function add(file: string) {
    files![file].push({ key: "", type: "string", value: "" });
  }

  async function save(event: SubmitEvent) {
    event.preventDefault();
    if (!files) return;
    saving = true;
    try {
      const clean = Object.fromEntries(
        Object.entries(files).map(([f, entries]) => [
          f,
          entries.filter((e) => e.key.trim() && e.value !== null && e.value !== ""),
        ]),
      );
      load((await api.savePluginSettings(id, clean)).files);
      toasts.show(`${name} settings saved`);
    } catch (e) {
      toasts.error(e);
    } finally {
      saving = false;
    }
  }
</script>

{#if files}
  <form onsubmit={save}>
    {#each schema as f (fieldId(f))}
      {@const value = entry(f)?.value ?? ""}
      {#if f.type === "boolean"}
        <label class="switch">
          <span class="text">
            <span class="name">{f.label}</span>
            {#if f.help}<small>{f.help}</small>{/if}
          </span>
          <input
            type="checkbox"
            role="switch"
            checked={value === "" ? f.default === "true" : value === "true"}
            onchange={(e) => setValue(f, String(e.currentTarget.checked))}
          />
        </label>
      {:else}
        <label class="field">
          <span class="name">{f.label}</span>
          {#if f.type === "choice"}
            <select
              value={value || f.default || ""}
              onchange={(e) => setValue(f, e.currentTarget.value)}
            >
              {#if !f.default}<option value="">Not set</option>{/if}
              {#each f.options as o (o.value)}<option value={o.value}>{o.label}</option>{/each}
            </select>
          {:else}
            <span class="secret">
              <input
                type={f.type === "int"
                  ? "number"
                  : f.type === "secret" && !revealed.includes(fieldId(f))
                    ? "password"
                    : "text"}
                {value}
                placeholder={f.default ? `Normally ${f.default}` : "Not set"}
                oninput={(e) => setValue(f, e.currentTarget.value)}
                autocomplete="off"
              />
              {#if f.type === "secret"}
                <button
                  class="btn"
                  type="button"
                  onclick={() =>
                    (revealed = revealed.includes(fieldId(f))
                      ? revealed.filter((shown) => shown !== fieldId(f))
                      : [...revealed, fieldId(f)])}
                  >{revealed.includes(fieldId(f)) ? "Hide" : "Show"}</button
                >
              {/if}
            </span>
          {/if}
          {#if f.help}<small>{f.help}</small>{/if}
        </label>
      {/if}
    {/each}

    {#if !schema.length && raw.every((r) => !r.entries.length)}
      <p>No settings yet. If this plugin has any, they show up here after you've used it once.</p>
    {/if}
    {#if raw.length}
      <details open={!schema.length && raw.some((r) => r.entries.length)}>
        <summary><ChevronDown size={16} strokeWidth={2} aria-hidden="true" />Raw settings</summary>
        {#each raw as { file, entries } (file)}
          <div class="file">
            {#if raw.length > 1}<span class="file-name">{file}</span>{/if}
            {#each entries as { entry: e, index } (index)}
              <div class="pair">
                <input
                  class="key"
                  bind:value={e.key}
                  placeholder="Key"
                  aria-label="Key"
                  readonly={e.default != null}
                  spellcheck="false"
                />
                {#if e.type === "boolean"}
                  <select bind:value={e.value} aria-label="Value of {e.key}">
                    <option value="">Not set</option>
                    <option value="true">true</option>
                    <option value="false">false</option>
                  </select>
                {:else}
                  <input
                    bind:value={e.value}
                    placeholder={e.default ? `Normally ${e.default}` : "Not set"}
                    type={/key|token|secret|password/i.test(e.key) ? "password" : "text"}
                    aria-label="Value of {e.key || 'the new key'}"
                    autocomplete="off"
                  />
                {/if}
              </div>
            {/each}
            <button class="btn" type="button" onclick={() => add(file)}
              ><Plus size={16} strokeWidth={2} aria-hidden="true" /> Add a key</button
            >
          </div>
        {/each}
      </details>
    {/if}
    {#if changed}
      <div>
        <button class="btn primary" disabled={saving}>{saving ? "Saving…" : "Save"}</button>
      </div>
    {/if}
  </form>
{:else if failed}
  <div class="failed">
    <p>Couldn't load this plugin's settings.</p>
    <button class="btn" onclick={fetchSettings}>Try again</button>
  </div>
{:else}
  <div class="spinner" role="status" aria-label="Loading settings"></div>
{/if}

<style>
  form {
    display: grid;
    gap: 16px;
    min-width: 0;
  }
  .switch {
    display: flex;
    align-items: center;
    justify-content: space-between;
    gap: 16px;
    min-height: 44px;
    cursor: pointer;
  }
  .text,
  .field {
    display: grid;
    gap: 6px;
    min-width: 0;
  }
  .text {
    gap: 3px;
  }
  .name {
    font-size: var(--fs-body);
    font-weight: 500;
  }
  small,
  p {
    margin: 0;
    color: var(--muted);
    font-size: var(--fs-body-sm);
    line-height: 1.5;
  }
  .secret {
    display: flex;
    gap: 8px;
    min-width: 0;
  }
  .secret input {
    flex: 1;
    min-width: 0;
  }
  summary {
    display: inline-flex;
    align-items: center;
    gap: 6px;
    min-height: 44px;
    padding-right: 8px;
    border-radius: var(--radius-sm);
    color: var(--muted);
    font-size: var(--fs-body);
    cursor: pointer;
    list-style: none;
  }
  summary::-webkit-details-marker {
    display: none;
  }
  summary:hover {
    color: var(--text);
  }
  summary > :global(svg) {
    transform: rotate(-90deg);
    transition: transform 150ms ease;
  }
  details[open] summary > :global(svg) {
    transform: none;
  }
  .file {
    display: grid;
    gap: 8px;
    justify-items: start;
  }
  .file + .file {
    margin-top: 20px;
  }
  .file-name {
    color: var(--muted);
    font-size: var(--fs-body-sm);
    overflow-wrap: anywhere;
  }
  .pair {
    display: grid;
    grid-template-columns: minmax(0, 2fr) minmax(0, 3fr);
    gap: 8px;
    width: 100%;
  }
  .key {
    font-family: ui-monospace, monospace;
    font-size: var(--fs-body-sm);
  }
  .failed {
    display: flex;
    flex-wrap: wrap;
    align-items: center;
    gap: 12px;
  }
  @media (prefers-reduced-motion: reduce) {
    summary > :global(svg) {
      transition: none;
    }
  }
</style>
