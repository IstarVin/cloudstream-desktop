import { api, ApiError, type PendingDevice } from "./api";

/** "ABC123" as "ABC 123". */
export function formatCode(code: string): string {
  const c = code.toUpperCase().replace(/[\s-]/g, "");
  return c.length > 3 ? `${c.slice(0, 3)} ${c.slice(3)}` : c;
}

/** Loopback addresses mean the request came from the server's own machine. */
export function describeAddress(address: string): string {
  if (/^(127\.|::1$|0:0:0:0:0:0:0:1$|::ffff:127\.)/.test(address) || address === "localhost")
    return "the server's own computer";
  return address;
}

/** The oldest request that hasn't been dismissed in this tab. */
export function nextRequest(
  pending: PendingDevice[],
  dismissed: ReadonlySet<string>,
): PendingDevice | undefined {
  return pending
    .filter((r) => !dismissed.has(r.id))
    .reduce<PendingDevice | undefined>(
      (best, r) => (!best || r.requestedAt < best.requestedAt ? r : best),
      undefined,
    );
}

/**
 * Polls the pending sign-ins while the page is visible: stops when hidden, resumes (with an immediate check) when
 * visible again, and stops for good on 404 (worker mode has no pending list) or 401 (signed out). Returns a cleanup function.
 */
export function watchPending(
  onChange: (pending: PendingDevice[]) => void,
  interval = 5000,
): () => void {
  let timer: ReturnType<typeof setInterval> | undefined;
  let stopped = false;
  let inflight = false;

  const tick = async () => {
    if (stopped || inflight) return;
    inflight = true;
    try {
      const pending = await api.pendingDevices();
      if (!stopped) onChange(pending);
    } catch (e) {
      // 404: worker mode has no pending list; 401: this session was revoked.
      if (e instanceof ApiError && (e.status === 404 || e.status === 401)) stop();
    } finally {
      inflight = false;
    }
  };
  const pause = () => {
    clearInterval(timer);
    timer = undefined;
  };
  const start = () => {
    if (stopped || timer !== undefined) return;
    void tick();
    timer = setInterval(tick, interval);
  };
  const onVisibility = () => (document.hidden ? pause() : start());
  const stop = () => {
    stopped = true;
    pause();
    document.removeEventListener("visibilitychange", onVisibility);
  };

  document.addEventListener("visibilitychange", onVisibility);
  if (!document.hidden) start();
  return stop;
}
