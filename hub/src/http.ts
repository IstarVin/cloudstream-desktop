export const encoder = new TextEncoder();
export const hex = (bytes: Uint8Array) =>
  Array.from(bytes, (b) => b.toString(16).padStart(2, "0")).join("");
export const random = () => hex(crypto.getRandomValues(new Uint8Array(32)));
export const digest = async (s: string) =>
  hex(new Uint8Array(await crypto.subtle.digest("SHA-256", encoder.encode(s))));

export const json = (data: unknown, status = 200, headers: HeadersInit = {}) =>
  new Response(JSON.stringify(data), {
    status,
    headers: { "content-type": "application/json", ...headers },
  });

export class Failure extends Error {
  constructor(
    readonly status: number,
    message: string,
  ) {
    super(message);
  }
}

/** The answer to a request that failed. What isn't a [Failure] stays unexplained to the client. */
export const failed = (e: unknown) =>
  json(
    { error: e instanceof Failure ? e.message : "Service unavailable" },
    e instanceof Failure ? e.status : 503,
  );

export function field(data: Record<string, unknown>, key: string, max = 256): string {
  const value = data[key];
  if (typeof value !== "string" || !value.length || value.length > max)
    throw new Failure(400, `Invalid ${key}`);
  return value;
}

/** The JSON object in the body, read no further than [limit] bytes. */
export async function readObject(
  request: Request,
  limit: number,
): Promise<Record<string, unknown>> {
  if (!request.headers.get("content-type")?.startsWith("application/json"))
    throw new Failure(400, "JSON required");
  const parts: string[] = [];
  const reader = request.body?.getReader();
  if (reader) {
    const decoder = new TextDecoder();
    let size = 0;
    while (true) {
      const { done, value } = await reader.read();
      if (done) break;
      size += value.byteLength;
      if (size > limit) {
        await reader.cancel();
        throw new Failure(400, "Request too large");
      }
      parts.push(decoder.decode(value, { stream: true }));
    }
    parts.push(decoder.decode());
  }
  let data: unknown;
  try {
    data = JSON.parse(parts.join(""));
  } catch {
    throw new Failure(400, "Invalid JSON");
  }
  if (!data || typeof data !== "object" || Array.isArray(data))
    throw new Failure(400, "Invalid JSON object");
  return data as Record<string, unknown>;
}
