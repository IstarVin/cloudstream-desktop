import type { PlayerCommand } from "./types";

const STEP_MS = 100;
/** A resting finger says so this often; the player gives up on a drag it hears nothing of. */
const KEEPALIVE_MS = 1000;

/**
 * A drag along the remote's progress bar, so the other player follows the finger. One request at a time, always for the
 * newest point, so a slow network skips points instead of falling behind. The app's Cast.kt (`RemoteScrub`) does the same.
 */
export function remoteScrub(
  /** Resolves once the player has been told. */
  send: (body: PlayerCommand) => Promise<unknown>,
) {
  let target = 0;
  let sent: number | null = null;
  let sentAt = 0;
  let busy = false;
  let timer: ReturnType<typeof setInterval> | undefined;

  function tick() {
    if (busy || (target === sent && Date.now() - sentAt < KEEPALIVE_MS)) return;
    sent = target;
    sentAt = Date.now();
    busy = true;
    const done = () => (busy = false);
    send({ type: "scrub", seconds: target }).then(done, done);
  }

  /** Lets go without saying where; the player carries on by itself. */
  function stop() {
    clearInterval(timer);
    timer = undefined;
    sent = null;
  }

  return {
    move(to: number, duration: number) {
      // Short of the very end, which would start the next episode under the finger.
      target = Math.max(0, Math.min(to, duration - 1));
      if (timer !== undefined) return;
      timer = setInterval(tick, STEP_MS);
      tick();
    },
    stop,
  };
}
