<script lang="ts">
  import { page } from "$app/state";
  import { api } from "#lib/api";
  import ConfirmDialog from "#lib/components/ConfirmDialog.svelte";
  import SearchField from "#lib/components/SearchField.svelte";
  import { watchedAgo } from "#lib/history-format";
  import {
    findTitles,
    languageOptions,
    LOCAL_KEY,
    LOCAL_KINDS,
    LOCAL_SORTS,
    LOCAL_TITLES_KEY,
    moved,
    refreshLibrary,
  } from "#lib/local";
  import { settingsHref } from "#lib/settings/pages";
  import { useSettings } from "#lib/settings/store.svelte";
  import { toasts } from "#lib/toast.svelte";
  import type { LocalFolderChange, LocalLibrary, LocalTitle } from "#lib/types";
  import { ArrowDown, ArrowUp, ChevronRight, Film, Folder, Tv } from "@lucide/svelte";
  import { createQuery, useQueryClient } from "@tanstack/svelte-query";
  import { untrack } from "svelte";
  import FolderPicker from "../local/FolderPicker.svelte";
  import MatchDialog from "../local/MatchDialog.svelte";
  import Group from "../ui/Group.svelte";
  import LinkRow from "../ui/LinkRow.svelte";
  import Notice from "../ui/Notice.svelte";
  import RetryNotice from "../ui/RetryNotice.svelte";
  import Row from "../ui/Row.svelte";
  import SelectRow from "../ui/SelectRow.svelte";
  import SettingsPage from "../ui/SettingsPage.svelte";
  import SwitchRow from "../ui/SwitchRow.svelte";
  import TextRow from "../ui/TextRow.svelte";

  // The source "Local" (docs/LOCAL_SOURCE.md): its folders, a page for each (`?folder=`), and which of TMDB's entries
  // its titles are (`?titles=`).
  const store = useSettings();
  const client = useQueryClient();
  const s = $derived(store.settings.data);
  const local = createQuery(() => ({
    queryKey: LOCAL_KEY,
    queryFn: api.local,
    refetchInterval: (query) => {
      const now = query.state.data;
      return now?.scanning || now?.tmdb.left ? 1500 : 15_000;
    },
  }));
  const l = $derived(local.data);

  /** What is different once titles came, went or were matched. */
  const contents = $derived(
    l &&
      JSON.stringify([
        l.folders.map((f) => [f.id, f.name, f.onHome, f.sort, f.wide, f.titles]),
        l.tmdb.matched,
        l.tmdb.unsure,
      ]),
  );
  let shown: string | undefined;
  $effect(() => {
    const now = contents;
    untrack(() => {
      if (shown !== undefined && now !== undefined && shown !== now) refreshLibrary(client);
      if (now !== undefined) shown = now;
    });
  });

  const base = settingsHref("local");
  const view = $derived(page.url.searchParams);
  const folder = $derived(l?.folders.find((f) => String(f.id) === view.get("folder")));
  const filter = $derived(view.get("titles"));

  const show = (library: LocalLibrary) => client.setQueryData(LOCAL_KEY, library);
  /** Does something to the library and shows what the server has after it. */
  async function act(what: () => Promise<LocalLibrary>): Promise<boolean> {
    // An answer already on its way would bring back what was before.
    await client.cancelQueries({ queryKey: LOCAL_KEY });
    try {
      show(await what());
      return true;
    } catch (e) {
      toasts.error(e);
      void local.refetch();
      return false;
    }
  }
  const change = (id: number, c: LocalFolderChange) => act(() => api.changeLocalFolder(id, c));
  const move = (ids: number[], from: number, by: number) =>
    act(() => api.orderLocalFolders(moved(ids, from, by)));

  let adding = $state(false);
  let removing = $state(false);
  async function remove() {
    const id = folder?.id;
    removing = false;
    if (id === undefined) return;
    // Leave the page before its folder goes.
    store.up(base);
    await act(() => api.removeLocalFolder(id));
  }

  const titles = createQuery(() => ({
    queryKey: LOCAL_TITLES_KEY,
    queryFn: api.localTitles,
    enabled: filter !== null,
  }));
  /** A title's page links here with its name. */
  let find = $derived(view.get("find") ?? "");
  const listed = $derived(
    findTitles(
      (titles.data ?? []).filter((t) => filter !== "check" || t.match === "unsure"),
      find,
    ),
  );
  const PAGE = 100;
  let most = $state(PAGE);
  let fixing = $state<LocalTitle | null>(null);

  const count = (n: number) => `${n} ${n === 1 ? "title" : "titles"}`;
  const taken = (t: LocalTitle) => {
    if (t.match === "new") return "Not looked up yet";
    if (t.match === "none") return "Not on TMDB";
    if (!t.found) return "No match";
    return `${t.found.name}${t.found.year ? ` (${t.found.year})` : ""}`;
  };
</script>

{#if folder}
  {@const ids = l!.folders.map((f) => f.id)}
  {@const at = ids.indexOf(folder.id)}
  <SettingsPage
    id="local"
    title={folder.name}
    intro={folder.location}
    back={{ href: base, label: "Local files" }}
  >
    {#if folder.error}<Notice tone="danger">
        <p>{folder.error}</p>
        <p>Its titles stay until it can be read again.</p>
      </Notice>{/if}
    <Group>
      <TextRow
        label="Name"
        help="Also the heading of its section on Home."
        value={folder.name}
        maxlength={80}
        onchange={(name) => change(folder.id, { name })}
      />
      <SelectRow
        label="What is in it"
        help={folder.kind === "other"
          ? "Each video stands by itself under its file's name."
          : "Shows are told by season and episode numbers. Say which it is if that goes wrong."}
        value={folder.kind}
        options={LOCAL_KINDS}
        onchange={(kind) => change(folder.id, { kind })}
      />
    </Group>
    <Group label="On Home">
      <SwitchRow
        label="Show as a section"
        help="Its titles can be found by search either way."
        checked={folder.onHome}
        onchange={(onHome) => change(folder.id, { onHome })}
      />
      {#if folder.onHome}
        <SelectRow
          label="Order"
          value={folder.sort}
          options={LOCAL_SORTS}
          onchange={(sort) => change(folder.id, { sort })}
        />
        <SwitchRow
          label="Wide pictures"
          help="Landscape instead of posters."
          checked={folder.wide}
          onchange={(wide) => change(folder.id, { wide })}
        />
        {#if ids.length > 1}
          <Row label="Place among the folders" help="{at + 1} of {ids.length}">
            <span class="moves">
              <button
                class="btn"
                aria-label="Move up"
                title="Move up"
                disabled={at === 0}
                onclick={() => move(ids, at, -1)}
                ><ArrowUp size={18} strokeWidth={1.8} aria-hidden="true" /></button
              >
              <button
                class="btn"
                aria-label="Move down"
                title="Move down"
                disabled={at === ids.length - 1}
                onclick={() => move(ids, at, 1)}
                ><ArrowDown size={18} strokeWidth={1.8} aria-hidden="true" /></button
              >
            </span>
          </Row>
        {/if}
      {/if}
    </Group>
    <Group>
      <Row label="Remove this folder" help="Only from the library. Its files stay where they are.">
        <button class="btn danger" onclick={() => (removing = true)}>Remove</button>
      </Row>
    </Group>
  </SettingsPage>

  {#if removing}
    <ConfirmDialog
      title="Remove {folder.name}?"
      confirm="Remove"
      onconfirm={remove}
      oncancel={() => (removing = false)}
    >
      <p>
        {folder.titles ? `Its ${count(folder.titles)} no longer show` : "It no longer shows"} in the source
        “Local”. No file is deleted, and what you watched is known again if you add the folder back.
      </p>
    </ConfirmDialog>
  {/if}
{:else if filter !== null}
  <SettingsPage
    id="local"
    title={filter === "check" ? "Titles to check" : "All titles"}
    intro="Which entry of TMDB each title is. Pick one to change it."
    back={{ href: base, label: "Local files" }}
  >
    <SearchField
      bind:value={find}
      label="Find a title or file"
      onsubmit={(e) => e.preventDefault()}
    />
    {#if titles.isPending}
      <Group><Row label="Loading…" /></Group>
    {:else if titles.isLoadingError}
      <RetryNotice what="the titles" />
    {:else if listed.length}
      <Group count={listed.length}>
        {#each listed.slice(0, most) as t (t.id)}
          <Row
            as="button"
            type="button"
            active
            label="{t.name}{t.year ? ` (${t.year})` : ''}"
            onclick={() => (fixing = t)}
          >
            {#snippet lead()}
              <span class="poster" aria-hidden="true">
                {#if t.show}<Tv size={18} strokeWidth={1.8} />{:else}<Film
                    size={18}
                    strokeWidth={1.8}
                  />{/if}
                {#if t.found?.poster}<img
                    src={t.found.poster}
                    alt=""
                    loading="lazy"
                    referrerpolicy="no-referrer"
                    onerror={(e) => e.currentTarget.setAttribute("hidden", "")}
                  />{/if}
              </span>
            {/snippet}
            {#snippet help()}
              <span class={["taken", { unsure: t.match === "unsure" }]}>{taken(t)}</span>
              <span class="file">{t.file}</span>
            {/snippet}
            <span class="chevron"
              ><ChevronRight size={18} strokeWidth={1.8} aria-hidden="true" /></span
            >
          </Row>
        {/each}
      </Group>
      {#if listed.length > most}
        <button class="btn" onclick={() => (most += PAGE)}>Show more</button>
      {/if}
    {:else}
      <Notice>
        <p>
          {find.trim()
            ? `Nothing called “${find.trim()}”.`
            : filter === "check"
              ? "Every title has its entry."
              : "There are no movies or shows in the folders yet."}
        </p>
      </Notice>
    {/if}
  </SettingsPage>

  {#if fixing}
    <MatchDialog
      title={fixing}
      onpicked={(library) => {
        show(library);
        refreshLibrary(client);
        fixing = null;
      }}
      onclose={() => (fixing = null)}
    />
  {/if}
{:else}
  <SettingsPage id="local">
    {#if local.isPending}
      <Group label="Folders"><Row label="Loading…" /></Group>
    {:else if !l}
      <RetryNotice what="the folders" />
    {:else}
      <Group
        label="Folders"
        count={l.folders.length || undefined}
        note="Movies and shows in these folders make up the source “Local”, which you choose on Home like any other. Files are only read, never changed."
      >
        {#each l.folders as f (f.id)}
          <Row as="a" active href="{base}?folder={f.id}" label={f.name} icon={Folder}>
            {#snippet help()}
              {#if f.error}<span class="error">{f.error}</span>
              {:else}{f.scannedAt ? count(f.titles) : "Not read yet"}{f.onHome
                  ? ""
                  : " · Not on Home"}<span class="file">{f.location}</span>{/if}
            {/snippet}
            <span class="chevron"
              ><ChevronRight size={18} strokeWidth={1.8} aria-hidden="true" /></span
            >
          </Row>
        {/each}
        <Row
          label={l.folders.length ? "Add another folder" : "Add your first folder"}
          help="It is a folder on the computer that runs the server."
        >
          <button
            class={["btn", { primary: !l.folders.length }]}
            disabled={!l.browsable}
            onclick={() => (adding = true)}>Add</button
          >
        </Row>
      </Group>

      {#if l.folders.length}
        <Group>
          <Row
            label="Look for changes"
            help={l.scanning
              ? "Reading the folders…"
              : `Last read ${watchedAgo(Math.max(...l.folders.map((f) => f.scannedAt))).toLowerCase()}. The server also looks when it starts and every six hours.`}
          >
            <button
              class="btn"
              disabled={l.scanning}
              aria-busy={l.scanning}
              onclick={() => act(api.scanLocal)}
              >{#if l.scanning}<span class="spinner"></span> Reading…{:else}Look now{/if}</button
            >
          </Row>
          {#if s && l.folders.length > 1}
            <SwitchRow
              label="Recently added"
              help="Starts the source's Home with what is new in any folder."
              checked={s.local_recent}
              onchange={async (local_recent) => {
                if (await store.save({ local_recent })) refreshLibrary(client);
              }}
            />
          {/if}
        </Group>
      {/if}

      {#if s}
        {#snippet credit()}
          Posters, descriptions and episode names come from
          <a href="https://www.themoviedb.org" target="_blank" rel="noopener noreferrer">TMDB</a>.
          This product uses the TMDB API but is not endorsed or certified by TMDB.
        {/snippet}
        <Group label="Details from TMDB" note={credit}>
          <SwitchRow
            label="Look titles up"
            help="Sends the names of your movies and shows to TMDB. Without it they keep the names of their files."
            checked={s.local_tmdb}
            onchange={async (local_tmdb) => {
              if (await store.save({ local_tmdb })) void local.refetch();
            }}
          />
          {#if s.local_tmdb}
            {#if l.folders.length && l.tmdb.key !== "none"}
              <LinkRow
                href="{base}?titles=check"
                label="Titles to check"
                help={l.tmdb.error ??
                  (l.tmdb.left
                    ? `Looking up ${count(l.tmdb.left)}…`
                    : l.tmdb.unsure
                      ? "TMDB has nothing like them, or several that fit."
                      : "Every title has its entry.")}
                value={String(l.tmdb.unsure)}
              />
              <LinkRow
                href="{base}?titles=all"
                label="All titles"
                help="To change one that was taken for something else."
              />
            {/if}
            <SelectRow
              label="Language"
              value={s.local_tmdb_language}
              options={languageOptions(s.local_tmdb_language)}
              onchange={async (local_tmdb_language) => {
                if (await store.save({ local_tmdb_language })) void local.refetch();
              }}
            />
            <TextRow
              label="API key"
              value={s.local_tmdb_key}
              placeholder={l.tmdb.key === "builtin" ? "The server's own" : "Needed"}
              spellcheck={false}
              onchange={async (key) => {
                if (await store.save({ local_tmdb_key: key.trim() })) void local.refetch();
              }}
            >
              {#snippet help()}
                {#if l.tmdb.key === "none"}<span class="unsure"
                    >This server came without a key, so nothing is looked up yet.</span
                  >{/if}
                {l.tmdb.key === "builtin"
                  ? "You can use your own, free from"
                  : "Get one for free at"}
                themoviedb.org/settings/api.
              {/snippet}
            </TextRow>
          {/if}
        </Group>
      {/if}
    {/if}
  </SettingsPage>

  {#if adding && l}
    <FolderPicker
      library={l}
      onadded={(library) => {
        adding = false;
        show(library);
      }}
      onclose={() => (adding = false)}
    />
  {/if}
{/if}

<style>
  .error {
    color: var(--danger);
  }
  .unsure {
    color: var(--warning);
  }
  .chevron {
    color: var(--muted);
  }
  .taken,
  .file {
    display: block;
    overflow-wrap: anywhere;
  }
  .file {
    font-size: var(--fs-body-sm);
  }
  .moves {
    display: flex;
    gap: 8px;
  }
  .moves .btn {
    width: 44px;
    padding: 0;
  }
  .poster {
    position: relative;
    display: grid;
    flex: none;
    place-items: center;
    width: 36px;
    aspect-ratio: 2 / 3;
    overflow: hidden;
    border-radius: 6px;
    background: var(--surface-2);
    color: var(--muted);
  }
  .poster img {
    position: absolute;
    inset: 0;
    width: 100%;
    height: 100%;
    object-fit: cover;
  }
  .spinner {
    width: 16px;
    height: 16px;
  }
</style>
