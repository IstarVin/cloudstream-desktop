/** dash.js error codes (its `Errors.js`) that leave picture and sound playing. */
const HARMLESS = new Set([
  12, // An external part of the manifest (XLink) couldn't be loaded.
  16, // The clock server didn't answer; dash.js goes by the local clock then.
  29, // The same as 12, reported by the downloader.
  33, // A subtitle segment couldn't be read.
]);

/**
 * Whether the `error` of a dash.js ERROR event means that this link can't play on. dash.js sends that event for
 * everything that goes wrong, also for a subtitle segment the host doesn't have.
 */
export function stopsDash(error: unknown): boolean {
  if (typeof error !== "object" || error === null) return true;
  const { code, data } = error as {
    code?: number;
    data?: { request?: { mediaType?: string | null } } | null;
  };
  if (code != null && HARMLESS.has(code)) return false;
  return data?.request?.mediaType !== "text";
}
