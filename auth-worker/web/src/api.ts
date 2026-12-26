export class ApiError extends Error {
  constructor(
    message: string,
    readonly status: number,
  ) {
    super(message);
  }
}

const SIGNED_OUT = "Sign in to continue";

/** The portal session is missing or over. A wrong password is a 401 too, but says something else. */
export const isSignedOut = (e: unknown) =>
  e instanceof ApiError && e.status === 401 && e.message === SIGNED_OUT;

export const messageOf = (e: unknown) =>
  e instanceof Error ? e.message : "Could not complete this action. Try again.";

export async function api<T = Record<string, string>>(path: string, data?: unknown): Promise<T> {
  let res: Response;
  try {
    res = await fetch("/api/" + path, {
      method: data === undefined ? "GET" : "POST",
      headers: data === undefined ? {} : { "content-type": "application/json" },
      body: data === undefined ? undefined : JSON.stringify(data),
    });
  } catch {
    throw new ApiError("Could not reach the account site. Check your connection.", 0);
  }
  // Cloudflare's own error pages aren't JSON.
  const result = (await res.json().catch(() => ({}))) as T & { error?: string };
  if (!res.ok)
    throw new ApiError(result.error || "Could not complete this action. Try again.", res.status);
  return result;
}
