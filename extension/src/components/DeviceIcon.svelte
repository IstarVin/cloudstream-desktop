<script lang="ts">
  import { Cast, Monitor, MonitorPlay, Smartphone, Tv } from "@lucide/svelte";
  import type { DeviceKind } from "../lib/types";

  // The same icon per kind of player as in the web UI (web/src/lib/components/device-icons.ts).
  let { kind, size = 20 }: { kind: DeviceKind; size?: number } = $props();
  const Icon = $derived(
    { mpv: MonitorPlay, tv: Tv, phone: Smartphone, web: Monitor }[kind] ?? Cast,
  );
</script>

<Icon {size} strokeWidth={1.8} aria-hidden="true" />
