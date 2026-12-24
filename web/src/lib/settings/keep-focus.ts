import type { Attachment } from "svelte/attachments";

const FOCUSABLE =
  "a[href], button:not(:disabled), input:not(:disabled), select:not(:disabled), textarea:not(:disabled)";

/**
 * Keeps the keyboard's place when the control in use is disabled while it works, or is gone once it has done its job (an
 * "Update" button): back to the control when it can be used again, else to the nearest one that is left.
 */
export const keepFocus: Attachment<HTMLElement> = (node) => {
  let held: HTMLElement | null = null;
  /** What `held` is in, nearest first. Noted while it has the focus: once removed, it no longer knows. */
  let around: Element[] = [];

  function focused(e: FocusEvent) {
    held = e.target as HTMLElement;
    around = [];
    for (let box = held.parentElement; box && node.contains(box); box = box.parentElement)
      around.push(box);
  }
  function blurred() {
    const left = held;
    queueMicrotask(() => {
      // Still there and usable, so it was the person who moved on.
      if (held === left && left?.isConnected && !left.matches(":disabled")) held = null;
    });
  }
  const observer = new MutationObserver(() => {
    if (!held || document.activeElement !== document.body) return;
    const next = held.isConnected
      ? held
      : around
          .filter((box) => box.isConnected)
          .map((box) => box.querySelector<HTMLElement>(FOCUSABLE))
          .find(Boolean);
    if (!next?.matches(":disabled")) next?.focus({ preventScroll: true });
  });

  node.addEventListener("focusin", focused);
  node.addEventListener("focusout", blurred);
  observer.observe(node, { childList: true, subtree: true, attributeFilter: ["disabled"] });
  return () => {
    observer.disconnect();
    node.removeEventListener("focusin", focused);
    node.removeEventListener("focusout", blurred);
  };
};
