<script lang="ts">
  import { page } from "$app/state";
  import { api } from "#lib/api";
  import ConfirmDialog from "#lib/components/ConfirmDialog.svelte";
  import {
    hasUpdate,
    OTHER_REPOSITORY,
    pluginCount,
    repositories,
    type RepoAction,
  } from "#lib/plugins";
  import { settingsHref } from "#lib/settings/pages";
  import { pluginSwitches } from "#lib/settings/plugin-switches.svelte";
  import { useSettings } from "#lib/settings/store.svelte";
  import { toasts } from "#lib/toast.svelte";
  import type { PluginSourceMode } from "#lib/types";
  import { createQuery, useQueryClient } from "@tanstack/svelte-query";
  import PluginList from "../PluginList.svelte";
  import RepositoryRows from "../RepositoryRows.svelte";
  import Group from "../ui/Group.svelte";
  import Notice from "../ui/Notice.svelte";
  import RetryNotice from "../ui/RetryNotice.svelte";
  import Row from "../ui/Row.svelte";
  import SelectRow from "../ui/SelectRow.svelte";
  import SettingsPage from "../ui/SettingsPage.svelte";
  import SwitchRow from "../ui/SwitchRow.svelte";

  const store = useSettings();
  const client = useQueryClient();
  const status = $derived(store.status.data);
  const building = $derived(!!status?.building);

  const plugins = createQuery(() => ({
    queryKey: ["plugins"],
    queryFn: api.plugins,
    refetchInterval: () => (building ? 2000 : false),
  }));
  const source = createQuery(() => ({
    queryKey: ["plugin-source"],
    queryFn: api.pluginSource,
    refetchInterval: () => (building ? 2000 : false),
  }));

  const src = $derived(source.data);
  const list = $derived(plugins.data ?? []);
  const repos = $derived(
    src?.mode === "repo"
      ? repositories(store.settings.data?.plugin_repo_urls ?? src.repoUrls, list, src)
      : [],
  );
  /** The repository whose plugins are open (`?repo=`); its own address, so Back works like on any other page. */
  const repo = $derived(repos.find((r) => r.url === page.url.searchParams.get("repo")));
  const updates = $derived(list.filter(hasUpdate));
  /** Plugins the server has but this browser doesn't list. */
  const hidden = $derived(plugins.data && status ? Math.max(0, status.plugins - list.length) : 0);

  const switches = pluginSwitches(client);

  /** What is running ("check", "all", "add-repo", "remove-repo" or a plugin id), so its own button can say so. */
  let working = $state<string | null>(null);
  const locked = $derived(working !== null || switches.busy || building);

  const act: RepoAction = async (key, fn) => {
    working = key;
    try {
      const r = await fn();
      client.setQueryData(["plugin-source"], "failed" in r ? r.source : r);
      const failed = "failed" in r ? Object.entries(r.failed) : [];
      if (failed.length)
        toasts.show("Some plugins weren't updated", true, undefined, {
          detail: failed.map(([name, why]) => `${name}: ${why}`).join("; "),
        });
      else if (key === "check" && !("failed" in r))
        toasts.show(
          r.updates.length
            ? `${r.updates.length} ${r.updates.length === 1 ? "update" : "updates"} found`
            : "Every plugin is up to date",
        );
    } catch (e) {
      toasts.error(e);
    } finally {
      working = null;
      // Updated plugins can add or drop providers.
      void client.invalidateQueries();
    }
  };

  async function addRepository(url: string): Promise<boolean> {
    if (working !== null) return false;
    working = "add-repo";
    try {
      await api.addRepository(url);
      await client.invalidateQueries();
      toasts.show("Repository added", false, undefined, {
        detail: "Open it to turn on its plugins.",
      });
      return true;
    } catch (e) {
      toasts.error(e);
      return false;
    } finally {
      working = null;
    }
  }

  let removing = $state(false);
  async function removeRepository() {
    const url = repo?.url;
    removing = false;
    if (!url || working !== null) return;
    working = "remove-repo";
    try {
      // What the server has now: a repository missing from the list sent back would be removed as well.
      const { plugin_repo_urls } = await api.settings();
      // Leave the page before its repository goes.
      store.up(settingsHref("plugins"));
      if (await store.save({ plugin_repo_urls: plugin_repo_urls.filter((u) => u !== url) }))
        setTimeout(() => void client.invalidateQueries(), 400);
    } catch (e) {
      toasts.error(e);
    } finally {
      working = null;
    }
  }

  /** The server unloads everything and loads from the new source. */
  async function setSource(plugin_source: PluginSourceMode) {
    if (await store.save({ plugin_source })) setTimeout(() => void client.invalidateQueries(), 400);
  }

  async function rebuild() {
    try {
      await api.rebuild();
      toasts.show("Rebuilding plugins");
      void client.invalidateQueries({ queryKey: ["status"] });
    } catch (e) {
      toasts.error(e);
    }
  }
  let log = $state<string | null>(null);

  const ago = (t: number) => {
    const m = Math.round((Date.now() - t) / 60000);
    if (m < 1) return "just now";
    if (m < 60) return `${m} min ago`;
    if (m < 1440) return `${Math.round(m / 60)} h ago`;
    return new Date(t).toLocaleDateString();
  };
</script>

{#snippet pluginList(shown: typeof list, empty: string)}
  <PluginList
    plugins={shown}
    loading={plugins.isPending}
    failed={plugins.isLoadingError}
    {empty}
    changes={switches.changes}
    {working}
    {building}
    changingPlugins={switches.busy}
    onenable={(targets, on) => switches.set(targets, on, store.save)}
    onaction={act}
  />
{/snippet}

{#snippet hiddenNotice()}
  {#if hidden > 0}
    <Notice>
      <p>
        {hidden} NSFW {hidden === 1 ? "plugin is" : "plugins are"} not listed.
      </p>
      {#snippet action()}<a class="btn" href={settingsHref("general")}>Change in General</a
        >{/snippet}
    </Notice>
  {/if}
{/snippet}

{#if repo}
  <SettingsPage
    id="plugins"
    title={repo.name}
    intro={repo.url === OTHER_REPOSITORY
      ? "Installed from repositories that are no longer in your list."
      : repo.url}
    back={{ href: settingsHref("plugins"), label: "Plugins" }}
  >
    {#if repo.error}<Notice tone="danger"><p>{repo.error}</p></Notice>{/if}
    {@render pluginList(
      repo.plugins,
      hidden > 0 ? "None of its plugins can be listed here." : "This repository has no plugins.",
    )}
    {@render hiddenNotice()}
    {#if repo.url !== OTHER_REPOSITORY}
      <Group>
        <Row label="Remove this repository" help="Also removes the plugins you installed from it.">
          <button class="btn danger" disabled={locked} onclick={() => (removing = true)}
            >Remove</button
          >
        </Row>
      </Group>
    {/if}
  </SettingsPage>

  {#if removing}
    <ConfirmDialog
      title="Remove {repo.name}?"
      confirm="Remove"
      onconfirm={removeRepository}
      oncancel={() => (removing = false)}
    >
      <p>
        {!plugins.data || hidden > 0
          ? "Its plugins go with it, for every device that uses this server."
          : repo.plugins.length
            ? `Its ${repo.plugins.length === 1 ? "plugin goes" : `${repo.plugins.length} plugins go`} with it, for every device that uses this server.`
            : "Nothing is installed from it."} You can add it again later.
      </p>
    </ConfirmDialog>
  {/if}
{:else}
  <SettingsPage id="plugins">
    {#if src?.error}<Notice tone="danger"><p>{src.error}</p></Notice>{/if}

    {#if updates.length}
      <Group>
        <Row
          label="{updates.length} {updates.length === 1 ? 'update' : 'updates'} available"
          help={updates.map((p) => p.name).join(", ")}
        >
          <button
            class="btn primary"
            disabled={locked}
            onclick={() => act("all", () => api.updatePlugins())}
          >
            {#if working === "all"}<span class="spinner"></span> Updating…{:else}Update{updates.length >
              1
                ? " all"
                : ""}{/if}
          </button>
        </Row>
      </Group>
    {/if}

    {#if source.isPending}
      <Group label="Repositories"><Row label="Loading plugins…" /></Group>
    {:else if !src}
      <RetryNotice what="the plugins" />
    {:else if src.mode === "repo"}
      {#if plugins.isLoadingError}<RetryNotice what="the plugins" />{/if}
      <Group
        label="Repositories"
        count={repos.length}
        note="Plugins bring the providers you browse and watch from. Open a repository to turn its plugins on or off."
      >
        <RepositoryRows
          {repos}
          adding={working === "add-repo"}
          {locked}
          href={(url) => `${settingsHref("plugins")}?repo=${encodeURIComponent(url)}`}
          describe={(r) =>
            plugins.data
              ? pluginCount(r.plugins)
              : plugins.isLoadingError
                ? "Couldn't load its plugins"
                : "Loading…"}
          onadd={addRepository}
        />
      </Group>
    {:else}
      {@render pluginList(list, "No plugins found in the local extensions repo.")}
    {/if}
    {@render hiddenNotice()}

    {#if src?.mode === "repo"}
      <Group label="Updates">
        {#if store.settings.data}
          <SwitchRow
            label="Update plugins automatically"
            help="Checks at startup and every few hours, and installs newer versions."
            checked={store.settings.data.auto_update_plugins ?? true}
            onchange={(auto_update_plugins) => store.save({ auto_update_plugins })}
          />
        {/if}
        <Row
          label="Check for updates"
          help={src.checkedAt ? `Last checked ${ago(src.checkedAt)}` : "Not checked yet"}
        >
          <button class="btn" disabled={locked} onclick={() => act("check", api.checkUpdates)}>
            {#if working === "check"}<span class="spinner"></span> Checking…{:else}Check now{/if}
          </button>
        </Row>
      </Group>
    {:else if src}
      <Group label="Local build">
        <Row label="Rebuild plugins" help="Built from {src.devPath}. New builds load on their own.">
          <button
            class="btn"
            disabled={building || switches.busy || !src.devAvailable}
            onclick={rebuild}
          >
            {#if building}<span class="spinner"></span> Building…{:else}Rebuild{/if}
          </button>
        </Row>
        <Row label="Build log" help="What the last build printed.">
          <button
            class="btn"
            aria-expanded={log !== null}
            onclick={async () => {
              try {
                log = log === null ? await api.buildLog() : null;
              } catch (e) {
                toasts.error(e);
              }
            }}>{log === null ? "Show" : "Hide"}</button
          >
        </Row>
        {#if log !== null}<div><pre>{log || "No build has run yet."}</pre></div>{/if}
      </Group>
    {/if}

    {#if src}
      <Group label="Advanced">
        <SelectRow
          label="Plugin source"
          help={status?.loopback === false
            ? "You can only change this on the server's own computer."
            : "Published plugins come from repositories; a local repo is built with Gradle."}
          value={src.mode}
          disabled={!status?.loopback || locked}
          options={[
            { value: "repo" as const, label: "Repositories" },
            {
              value: "dev" as const,
              label: src.devAvailable
                ? "Local extensions repo"
                : "Local extensions repo (not found)",
              disabled: !src.devAvailable,
            },
          ]}
          onchange={setSource}
        />
      </Group>
    {/if}
  </SettingsPage>
{/if}

<style>
  pre {
    max-height: 320px;
    margin: 0;
    padding: 12px 16px;
    overflow: auto;
    color: var(--muted);
    font-size: var(--fs-sm);
    white-space: pre-wrap;
    border-radius: 0 0 var(--radius-card) var(--radius-card);
  }
  /* The card would clip a ring outside it. */
  pre:focus-visible {
    outline-offset: -2px;
  }
  .spinner {
    width: 16px;
    height: 16px;
  }
</style>
