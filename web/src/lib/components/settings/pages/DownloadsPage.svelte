<script lang="ts">
  import { downloads } from "#lib/downloads.svelte";
  import { settingsHref } from "#lib/settings/pages";
  import { useSettings } from "#lib/settings/store.svelte";
  import { missingTools } from "#lib/settings/summary";
  import Group from "../ui/Group.svelte";
  import Notice from "../ui/Notice.svelte";
  import Row from "../ui/Row.svelte";
  import SelectRow from "../ui/SelectRow.svelte";
  import SettingsPage from "../ui/SettingsPage.svelte";
  import SwitchRow from "../ui/SwitchRow.svelte";

  const store = useSettings();
  const tools = $derived(store.status.data?.downloads);
  const missing = $derived(tools ? missingTools(tools) : []);

  async function recheck() {
    await downloads.recheckTools();
    await store.status.refetch();
  }

  /** The choices, plus the stored value when it isn't one of them, so the row never shows a value that isn't set. */
  const numbers = (choices: number[], current: number) =>
    (choices.includes(current) ? choices : [...choices, current].sort((a, b) => a - b)).map(
      (n) => ({ value: n, label: String(n) }),
    );
</script>

<SettingsPage id="downloads">
  {#if tools && !tools.enabled}
    <Notice>
      <p>Downloads are turned off on this server.</p>
      <p>Set <code>downloads.enabled</code> in its config.toml to turn them on.</p>
    </Notice>
  {:else if missing.length}
    <Notice tone="danger">
      <p>
        Downloads won't start until {missing.join(" and ")}
        {missing.length > 1 ? "are" : "is"} installed.
      </p>
      <p>Install {missing.length > 1 ? "them" : "it"} on the computer that runs the server.</p>
      {#snippet action()}{@render recheckButton()}{/snippet}
    </Notice>
  {/if}

  {#snippet server(s)}
    <Group label="What gets downloaded">
      <SelectRow
        label="Download profile"
        value={s.download_source_profile}
        options={[
          ...s.source_profiles.map((p) => ({ value: p.id, label: p.name })),
          ...(s.source_profiles.some((p) => p.id === s.download_source_profile)
            ? []
            : [
                {
                  value: s.download_source_profile,
                  label: `Unknown profile (${s.download_source_profile})`,
                },
              ]),
        ]}
        onchange={(download_source_profile) => store.save({ download_source_profile })}
      >
        {#snippet help()}
          Decides which link is downloaded. Its priorities are set in Source priority. To pick a
          link yourself, right-click or hold a download button.
        {/snippet}
      </SelectRow>
      <SwitchRow
        label="Save subtitles"
        help="Up to three in your language, next to the video."
        checked={s.download_subtitles}
        onchange={(download_subtitles) => store.save({ download_subtitles })}
      />
    </Group>

    <Group label="Speed">
      <SelectRow
        label="Downloads at once"
        help="The rest wait their turn."
        value={s.download_concurrent}
        options={numbers([1, 2, 3, 4, 5], s.download_concurrent)}
        onchange={(download_concurrent) => store.save({ download_concurrent })}
      />
      <SelectRow
        label="Connections per download"
        help="More can be faster, but some hosts block clients that open many."
        value={s.download_connections}
        options={numbers(
          Array.from({ length: 16 }, (_, i) => i + 1),
          s.download_connections,
        )}
        onchange={(download_connections) => store.save({ download_connections })}
      />
    </Group>

    {#if tools?.enabled}
      <Group label="Tools on the server">
        {@render tool("yt-dlp", "Downloads streams.", tools.ytDlp, true)}
        {@render tool("aria2c", "Downloads files.", tools.aria2c, true)}
        {@render tool(
          "ffmpeg",
          "Puts finished streams in an .mkv file. Without it they stay as they come.",
          tools.ffmpeg,
          false,
        )}
        <!-- The notice above has the button when a needed tool is missing. -->
        {#if !tools.ffmpeg && !missing.length}
          <Row label="Installed it since?" help="The server looks for its tools again.">
            {@render recheckButton()}
          </Row>
        {/if}
      </Group>
    {/if}
  {/snippet}
</SettingsPage>

{#snippet recheckButton()}
  <button
    class="btn"
    onclick={recheck}
    disabled={downloads.checking}
    aria-busy={downloads.checking}
  >
    {downloads.checking ? "Checking…" : "Re-check"}
  </button>
{/snippet}

{#snippet tool(name: string, what: string, version: string | null | undefined, needed: boolean)}
  <Row label={name} help={what}>
    <span class={["version", { missing: !version && needed }]}>{version ?? "Not installed"}</span>
  </Row>
{/snippet}

<style>
  code {
    color: var(--text);
    font-size: var(--fs-body-sm);
  }
  .version {
    color: var(--muted);
    font-size: var(--fs-body);
    text-align: right;
    overflow-wrap: anywhere;
  }
  .version.missing {
    color: var(--danger);
  }
</style>
