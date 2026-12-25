<script lang="ts">
  import { useSettings } from "#lib/settings/store.svelte";
  import Group from "../ui/Group.svelte";
  import Notice from "../ui/Notice.svelte";
  import SettingsPage from "../ui/SettingsPage.svelte";
  import SwitchRow from "../ui/SwitchRow.svelte";
  import TextRow from "../ui/TextRow.svelte";

  const store = useSettings();
  const status = $derived(store.status.data);
</script>

<SettingsPage id="desktop-player" intro="For videos you play in mpv on the server's own screen.">
  {#if status && !status.mpvAvailable}
    <Notice>
      <p>This server can't open mpv, so these settings have no effect.</p>
      <p>It needs mpv installed and a screen to show it on.</p>
    </Notice>
  {/if}

  {#snippet server(s)}
    <Group>
      <SwitchRow
        label="Send every stream through the proxy"
        help="Only needed when a site rejects mpv's own requests."
        checked={s.proxy_all}
        onchange={(proxy_all) => store.save({ proxy_all })}
      />
      <TextRow
        label="Extra mpv options"
        placeholder="--fullscreen"
        spellcheck={false}
        stacked
        disabled={status?.loopback !== true}
        value={s.mpv_extra_args.join(" ")}
        onchange={(args) => store.save({ mpv_extra_args: args.split(/\s+/).filter(Boolean) })}
      >
        {#snippet help()}
          {#if status?.loopback === false}
            You can only change these on the server's own computer.
          {:else}
            Used the next time mpv starts, for example <code>--profile=gpu-hq</code>
          {/if}
        {/snippet}
      </TextRow>
    </Group>
  {/snippet}
</SettingsPage>

<style>
  code {
    color: var(--text);
    font-size: var(--fs-body-sm);
    white-space: nowrap;
  }
</style>
