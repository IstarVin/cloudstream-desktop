<script lang="ts">
  import { MonitorSmartphone } from "@lucide/svelte";
  import type { DeviceRequest } from "../api";
  import { describeAddress } from "../device-requests";

  /** Which device asks to sign in, from where and when. */
  let { request, id }: { request: DeviceRequest; id: string } = $props();

  const time = $derived(
    new Date(request.requestedAt).toLocaleTimeString([], { hour: "numeric", minute: "2-digit" }),
  );
</script>

<div class="heading">
  <span class="row-tile" aria-hidden="true"><MonitorSmartphone size={20} strokeWidth={1.8} /></span>
  <div class="words">
    <h2 {id} tabindex="-1">{request.deviceName} wants to sign in</h2>
    <p>From {describeAddress(request.address)} at <span class="time">{time}</span></p>
  </div>
</div>

<style>
  .heading {
    display: flex;
    align-items: flex-start;
    gap: 12px;
  }
  .words {
    min-width: 0;
  }
  h2 {
    color: var(--text);
    font-size: var(--fs-title);
    font-weight: 600;
    line-height: 24px;
    text-wrap: balance;
    overflow-wrap: anywhere;
    outline: none;
  }
  p {
    margin: 2px 0 0;
    color: var(--muted);
    font-size: var(--fs-body-sm);
    line-height: 18px;
    overflow-wrap: anywhere;
  }
  .time {
    white-space: nowrap;
  }
</style>
