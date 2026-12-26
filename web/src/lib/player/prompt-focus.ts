/** For a prompt over the picture: if it goes away with the focus on it, the player gets the focus, not the page. */
export function handsBackFocus(node: HTMLElement) {
  let player: HTMLElement | null = null;
  const into = () => (player = node.closest<HTMLElement>(".player"));
  // Focus that goes to something else is that thing's now; a removed element's blur names nothing.
  const away = (e: FocusEvent) => {
    if (e.relatedTarget && !node.contains(e.relatedTarget as Node)) player = null;
  };
  node.addEventListener("focusin", into);
  node.addEventListener("focusout", away);
  return () => {
    node.removeEventListener("focusin", into);
    node.removeEventListener("focusout", away);
    const to = player;
    // Once it is out of the page.
    queueMicrotask(() => {
      if (to && document.activeElement === document.body) to.focus({ preventScroll: true });
    });
  };
}
