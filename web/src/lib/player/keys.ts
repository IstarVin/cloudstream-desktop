/** What has the focus when a key is pressed: a text field, one of the sliders, something in a panel, or the rest. */
export type Focus = "field" | "seek" | "volume" | "panel" | "other";

/** A slider's jumps and, in a list, scrolling. */
const PAGING = ["Home", "End", "PageUp", "PageDown"];
const ARROWS = ["ArrowLeft", "ArrowRight", "ArrowUp", "ArrowDown"];
const ONCE = [" ", "k", "f", "m", "N", "P", "s", "c", "Escape"];

/** Whether the focused thing keeps this key, so it is no player shortcut. */
export function keptByFocus(key: string, focus: Focus): boolean {
  if (key === "Escape") return false;
  switch (focus) {
    case "field":
      return true;
    // Its arrows would move by a tenth of a second, so the player seeks by its own step instead.
    case "seek":
      return PAGING.includes(key);
    case "volume":
      return PAGING.includes(key) || key === "ArrowLeft" || key === "ArrowRight";
    case "panel":
      return PAGING.includes(key) || ARROWS.includes(key);
    default:
      return false;
  }
}

/** A held key goes on seeking and changing the volume; the other shortcuts happen once. */
export function heldRepeat(key: string, repeat: boolean): boolean {
  return repeat && (ONCE.includes(key) || /^[0-9]$/.test(key));
}
