<script lang="ts">
  import { api } from "#lib/api";
  import { useSettings } from "#lib/settings/store.svelte";
  import { BROWSER_MODES } from "#lib/settings/summary";
  import { toasts } from "#lib/toast.svelte";
  import type { BrowserMode, BrowserStatus } from "#lib/types";
  import { createQuery, useQueryClient } from "@tanstack/svelte-query";
  import Group from "../ui/Group.svelte";
  import Notice from "../ui/Notice.svelte";
  import RetryNotice from "../ui/RetryNotice.svelte";
  import Row from "../ui/Row.svelte";
  import SelectRow from "../ui/SelectRow.svelte";
  import SettingsPage from "../ui/SettingsPage.svelte";

  const store = useSettings();
  const client = useQueryClient();
  const browser = createQuery(() => ({
    queryKey: ["browser"],
    queryFn: api.browser,
    refetchInterval: 5000,
  }));
  const b = $derived(browser.data);
  let working = $state(false);

  async function act(fn: () => Promise<BrowserStatus>) {
    working = true;
    try {
      client.setQueryData(["browser"], await fn());
    } catch (e) {
      toasts.error(e);
    } finally {
      working = false;
    }
  }

  /** The server stops a running browser so the next request starts it in the new mode. */
  async function setMode(chromium_mode: BrowserMode) {
    if (await store.save({ chromium_mode }))
      void client.invalidateQueries({ queryKey: ["browser"] });
  }

  const activity = $derived(
    !b
      ? ""
      : !b.running
        ? "Starts when a plugin needs it."
        : b.mode === "headed"
          ? "Running in a window on the server."
          : b.mode === "xvfb"
            ? "Running on a virtual display."
            : "Running without a window.",
  );
</script>

<SettingsPage
  id="browser"
  intro="Some sites only work in a real browser. The server runs Chromium in the background for them."
>
  {#if b && !b.executable}
    <Notice tone="danger">
      <p>Chromium isn't installed on the server.</p>
      <p>Sites behind a Cloudflare check won't load until it is.</p>
    </Notice>
  {:else if b?.error}
    <Notice tone="danger"><p>{b.error}</p></Notice>
  {:else if browser.isError && store.settings.data}
    <RetryNotice what="the browser's status" />
  {/if}

  {#snippet server(s)}
    <Group
      note="Cloudflare often refuses a browser without a window. A virtual display passes more checks; a visible window lets you click through them yourself. Checks that still fail show a Solve button."
    >
      <Row label="Chromium" help={activity}>
        {#if b?.running}<button class="btn" disabled={working} onclick={() => act(api.stopBrowser)}
            >Stop</button
          >{/if}
      </Row>
      <SelectRow
        label="How it runs"
        value={s.chromium_mode}
        options={BROWSER_MODES.map((m) => ({ value: m.id, label: m.name }))}
        onchange={setMode}
      />
    </Group>
    {#if b?.clearances.length}
      <Group
        label="Passed Cloudflare checks"
        count={b.clearances.length}
        note="Reused until the site asks again. Forget one to solve it from scratch."
      >
        {#each b.clearances as host (host)}
          <Row label={host}>
            <button
              class="btn"
              disabled={working}
              aria-label="Forget {host}"
              onclick={() => act(() => api.forgetClearance(host))}>Forget</button
            >
          </Row>
        {/each}
      </Group>
    {/if}
  {/snippet}
</SettingsPage>
