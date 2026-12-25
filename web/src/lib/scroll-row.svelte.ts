/** A side-scrolling row's arrows: whether there is more either way, and a step there. */
export class ScrollRow {
  canBack = $state(false);
  canForward = $state(false);
  #track: HTMLElement | undefined;

  measure = () => {
    const track = this.#track;
    if (!track) return;
    this.canBack = track.scrollLeft > 2;
    this.canForward = track.scrollLeft + track.clientWidth < track.scrollWidth - 2;
  };

  /** An attachment for the scrolling element, which also wants `measure` on its `scroll` event. */
  observe = (element: HTMLElement) => {
    this.#track = element;
    const resize = new ResizeObserver(this.measure);
    resize.observe(element);
    const mutations = new MutationObserver(this.measure);
    mutations.observe(element, { childList: true, subtree: true });
    this.measure();
    return () => {
      resize.disconnect();
      mutations.disconnect();
    };
  };

  step(direction: number) {
    const track = this.#track;
    track?.scrollBy({
      left: direction * track.clientWidth * 0.85,
      behavior: matchMedia("(prefers-reduced-motion: reduce)").matches ? "instant" : "smooth",
    });
  }
}
