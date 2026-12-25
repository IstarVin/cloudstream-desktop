import { api } from "./api";

/** The first and the longest wait between looks for a server that can't be reached. */
const RETRY_MS = [2000, 15_000];

export const SERVER_AWAY = "Can't reach the server, trying again…";

/**
 * Waits for the server to answer: "there" when it does right away, "back" when it was away. [onAway] is called for each
 * time it doesn't. Null once this is no longer [wanted].
 */
export async function awaitServer(
  wanted: () => boolean,
  onAway: () => void,
): Promise<"there" | "back" | null> {
  let away = false;
  let [wait] = RETRY_MS;
  while (!(await api.reachable())) {
    if (!wanted()) return null;
    away = true;
    onAway();
    await new Promise((resolve) => setTimeout(resolve, wait));
    wait = Math.min(wait * 1.5, RETRY_MS[1]);
  }
  if (!wanted()) return null;
  return away ? "back" : "there";
}
