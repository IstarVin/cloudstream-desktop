<script lang="ts">
  import { api } from "#lib/api";
  import { hostOf, type RepoAction } from "#lib/plugins";
  import { toasts } from "#lib/toast.svelte";
  import type { PluginInfo, Settings, Status } from "#lib/types";
  import { ArrowLeft, RefreshCw } from "@lucide/svelte";
  import { createQuery, useQueryClient } from "@tanstack/svelte-query";
  import { onDestroy } from "svelte";
  import PluginList from "./PluginList.svelte";
  import PluginSourcePanel from "./PluginSourcePanel.svelte";
  import RepositoryList from "./RepositoryList.svelte";

  let {
    settings,
    status,
    hidden,
    save,
  }: {
    settings: Settings | undefined;
    status: Status | undefined;
    hidden: boolean;
    save: (patch: Partial<Settings>) => Promise<void>;
  } = $props();

  const client = useQueryClient();

  const plugins = createQuery(() => ({
    queryKey: ["plugins"],
    queryFn: api.plugins,
    refetchInterval: () => (status?.building ? 2000 : false),
  }));

  const source = createQuery(() => ({
    queryKey: ["plugin-source"],
    queryFn: api.pluginSource,
    refetchInterval: () => (status?.building ? 2000 : false),
  }));

  let selectedRepo = $state<string | null>(null);
  // Keep the requested state until the runtime has actually loaded or unloaded the plugin.
  let pluginChanges = $state<Record<string, boolean>>({});
  let pluginErrors = $state<Record<string, string>>({});
  const changingPlugins = $derived(Object.keys(pluginChanges).length > 0);
  let disposed = false;
  onDestroy(() => {
    disposed = true;
  });

  async function setEnabled(target: PluginInfo, enabled: boolean) {
    const { id, name } = target;
    if (pluginChanges[id] !== undefined) return;
    pluginChanges[id] = enabled;
    delete pluginErrors[id];
    try {
      // This saves the preference; the host loads/unloads asynchronously after it returns.
      await api.setPluginEnabled(id, enabled);
      const deadline = Date.now() + 120_000;
      while (!disposed && Date.now() < deadline) {
        const [list, host] = await Promise.all([api.plugins(), api.status()]);
        if (disposed) return;
        client.setQueryData(["plugins"], list);
        client.setQueryData(["status"], host);
        const plugin = list.find((p) => p.id === id);
        if (!plugin)
          throw new Error(`${name} is no longer in this source. Refresh the plugin list.`);
        const settled =
          plugin.enabled === enabled &&
          (enabled
            ? plugin.status === "loaded" ||
              plugin.status === "error" ||
              (plugin.status === "missing" && !host.building)
            : plugin.status === "disabled");
        if (settled) {
          if (enabled && plugin.status !== "loaded") {
            throw new Error(
              plugin.error ?? `${name} could not be loaded. Check its details and try again.`,
            );
          }
          toasts.show(`${name} ${enabled ? "enabled" : "disabled"}`);
          return;
        }
        await new Promise((resolve) => setTimeout(resolve, 750));
      }
      if (!disposed)
        throw new Error(
          `${name} is taking longer than expected. Refresh the plugin list to check its status.`,
        );
    } catch (e) {
      if (!disposed) {
        pluginErrors[id] = e instanceof Error ? e.message : String(e);
        toasts.error(e);
      }
    } finally {
      if (!disposed) {
        delete pluginChanges[id];
        // Provider lists and settings must reflect the completed operation too.
        client.invalidateQueries();
      }
    }
  }

  async function rebuild() {
    await api.rebuild().catch(toasts.error);
    toasts.show("Rebuilding plugins…");
    client.invalidateQueries({ queryKey: ["status"] });
  }

  /** The source the server loads plugins from; it unloads everything and loads from the new one. */
  async function setSource(patch: Partial<Settings>) {
    await save(patch);
    setTimeout(() => client.invalidateQueries(), 400);
  }

  async function setAutoUpdate(on: boolean) {
    await save({ auto_update_plugins: on });
    // Read from the cache: the `settings` prop catches up only later.
    return client.getQueryData<Settings>(["settings"])?.auto_update_plugins ?? true;
  }

  // Repo mode: which action is running ("check", "all", "add-repo" or a plugin id), so its button shows a spinner.
  let working = $state<string | null>(null);
  const locked = $derived(working !== null || changingPlugins || !!status?.building);
  const repoAction: RepoAction = async (key, fn) => {
    working = key;
    try {
      const r = await fn();
      if ("failed" in r) {
        client.setQueryData(["plugin-source"], r.source);
        const failed = Object.entries(r.failed);
        if (failed.length) toasts.error(new Error(failed.map(([n, e]) => `${n}: ${e}`).join("; ")));
      } else client.setQueryData(["plugin-source"], r);
    } catch (e) {
      toasts.error(e);
    } finally {
      working = null;
      // Updated plugins can add or drop providers.
      client.invalidateQueries();
    }
  };

  const src = $derived(source.data);
  const repo = $derived(src?.mode === "repo");

  const repoUrls = $derived(settings?.plugin_repo_urls ?? []);
  async function addRepo(url: string): Promise<boolean> {
    if (working !== null) return false;
    working = "add-repo";
    try {
      await api.addRepository(url);
      await client.invalidateQueries();
      return true;
    } catch (e) {
      toasts.error(e);
      return false;
    } finally {
      working = null;
    }
  }
  async function removeRepo(u: string) {
    if (!confirm(`Remove this repository? Plugins installed from it are removed too.\n\n${u}`))
      return;
    await setSource({ plugin_repo_urls: repoUrls.filter((x) => x !== u) });
    if (selectedRepo === u) selectedRepo = null;
  }
</script>

<section {hidden} aria-labelledby="plugins-heading">
  <div class="row-head">
    <div class="section-heading">
      <h2 id="plugins-heading">Plugins</h2>
      <p>Manage the plugins that bring your providers to Cloudstream.</p>
    </div>
    {#if repo}
      <button class="btn" onclick={() => repoAction("check", api.checkUpdates)} disabled={locked}>
        {#if working === "check" || (working === null && status?.building)}<span class="spinner"
          ></span> Checking…{:else}<RefreshCw size={18} strokeWidth={1.8} aria-hidden="true" /> Check
          for updates{/if}
      </button>
    {:else if src}
      <button
        class="btn"
        onclick={rebuild}
        disabled={status?.building || changingPlugins || !src.devAvailable}
      >
        {#if status?.building}<span class="spinner"></span> Building…{:else}<RefreshCw
            size={18}
            strokeWidth={1.8}
            aria-hidden="true"
          /> Rebuild{/if}
      </button>
    {/if}
  </div>
  {#if settings && src}
    <PluginSourcePanel
      {src}
      {status}
      {working}
      {locked}
      autoUpdate={settings.auto_update_plugins ?? true}
      onsource={setSource}
      onautoupdate={setAutoUpdate}
      onaction={repoAction}
    />
  {/if}

  {#if repo && !selectedRepo}
    <RepositoryList
      urls={repoUrls}
      {src}
      adding={working === "add-repo"}
      {locked}
      onselect={(u) => (selectedRepo = u)}
      onadd={addRepo}
      onremove={removeRepo}
    />
  {:else}
    {#if repo && selectedRepo}
      <div class="repo-detail-heading">
        <button class="link-btn repo-back" onclick={() => (selectedRepo = null)}>
          <ArrowLeft size={18} aria-hidden="true" /> Repositories</button
        >
        <h3>
          {src?.repos?.find((r) => r.url === selectedRepo)?.name || hostOf(selectedRepo)}
        </h3>
      </div>
    {/if}
    <PluginList
      plugins={plugins.data ?? []}
      loading={plugins.isPending}
      failed={plugins.isError}
      onretry={() => plugins.refetch()}
      {src}
      {selectedRepo}
      changes={pluginChanges}
      errors={pluginErrors}
      {working}
      building={!!status?.building}
      {changingPlugins}
      onenable={setEnabled}
      onaction={repoAction}
    />
  {/if}
</section>

<style>
  h3 {
    font-size: 13px;
    font-weight: 600;
    color: var(--muted);
    margin: 0;
  }
  .row-head {
    display: flex;
    align-items: flex-start;
    justify-content: space-between;
    gap: 20px;
    padding-bottom: 20px;
    border-bottom: 1px solid var(--line);
  }
  .row-head .section-heading {
    border: 0;
    padding: 0;
  }
  .link-btn {
    color: var(--accent);
    font-weight: 600;
    min-height: 44px;
  }
  .repo-detail-heading {
    display: grid;
    justify-items: start;
    gap: 16px;
  }
  .repo-back {
    display: inline-flex;
    align-items: center;
    gap: 8px;
  }
  @media (max-width: 699px) {
    .row-head {
      flex-wrap: wrap;
      gap: 16px;
    }
  }
</style>
