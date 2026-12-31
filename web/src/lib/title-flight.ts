/** The way of a title page's logo or name from the backdrop into the header, in step with the scroll. */

export interface Flight {
  /** The logo's address; null while the name stands there. */
  logo: string | null;
  name: string;
  /** Lays the copy out over the one on the backdrop, as that is with the page at its top. */
  style: string;
  /** How far the copy moves sideways, and how far the page scrolls before it is in the header. */
  x: number;
  distance: number;
  /** Its size there. */
  scale: number;
  /** The name is on more than one line, which the header hasn't room for. */
  wrapped: boolean;
}

/** The header's height without the inset above it, and the most of it that a logo or name takes. */
const BAR = 56;
const LOGO = 28;
const NAME = 40;

/** Where `brand`'s logo or name is, and where it goes in `header`, whose own single line is `line`. */
export function flightOf(
  brand: HTMLElement,
  header: HTMLElement,
  line: HTMLElement,
): Flight | undefined {
  const logo = brand.querySelector<HTMLImageElement>("img:not(.loading)");
  // Nothing shows yet, so there is nothing to copy.
  if (!logo && brand.querySelector(".waiting")) return undefined;
  const element = logo ?? brand.querySelector<HTMLElement>("h1, p");
  if (!element) return undefined;
  const box = element.getBoundingClientRect();
  if (!box.width || !box.height) return undefined;
  // What shows of a name is narrower than its box, and needn't be in its middle.
  let ink = { left: box.left, width: box.width };
  if (!logo) {
    const range = document.createRange();
    range.selectNodeContents(element);
    ink = range.getBoundingClientRect();
  }
  const top = box.top + window.scrollY;
  const inset = parseFloat(getComputedStyle(header).paddingTop) || 0;
  const middle = ink.left + ink.width / 2;
  const distance = top + box.height / 2 - (inset + BAR / 2);
  if (distance <= 0) return undefined;

  const width = header.clientWidth;
  const style = getComputedStyle(element);
  const scale = logo
    ? Math.min(1, LOGO / box.height, width / 2 / box.width)
    : Math.min(
        1,
        parseFloat(getComputedStyle(line).fontSize) / parseFloat(style.fontSize),
        NAME / box.height,
        (width - 128) / ink.width,
      );
  const lines = logo ? 1 : Math.round(box.height / parseFloat(style.lineHeight));

  return {
    logo: logo?.src ?? null,
    name: element.textContent ?? "",
    style: [
      `left:${box.left}px`,
      `top:${top}px`,
      `width:${box.width}px`,
      `height:${box.height}px`,
      `transform-origin:${middle - box.left}px 50%`,
      ...(logo
        ? []
        : [
            `font-size:${style.fontSize}`,
            `line-height:${style.lineHeight}`,
            `text-align:${style.textAlign}`,
          ]),
    ].join(";"),
    x: width / 2 - middle,
    distance,
    scale,
    wrapped: lines > 1,
  };
}

type ScrollTimelines = {
  ScrollTimeline?: new (options: { source: Element }) => AnimationTimeline;
};

/**
 * Runs the keyframes as the page scrolls from `from` to `to`, and returns what stops them. A scroll timeline moves in
 * step with the scroll itself; a browser without one follows the scroll events, which can be a frame behind.
 */
export function drive(
  element: Element,
  keyframes: PropertyIndexedKeyframes,
  from: number,
  to: number,
): () => void {
  const { ScrollTimeline } = window as ScrollTimelines;
  if (ScrollTimeline) {
    const animation = element.animate(keyframes, {
      fill: "both",
      timeline: new ScrollTimeline({ source: document.documentElement }),
      rangeStart: `${from}px`,
      rangeEnd: `${to}px`,
    } as KeyframeAnimationOptions);
    return () => animation.cancel();
  }
  // A millisecond for each pixel.
  const animation = element.animate(keyframes, {
    fill: "both",
    delay: from,
    duration: Math.max(1, to - from),
  });
  animation.pause();
  const follow = () => (animation.currentTime = window.scrollY);
  follow();
  window.addEventListener("scroll", follow, { passive: true });
  return () => {
    window.removeEventListener("scroll", follow);
    animation.cancel();
  };
}
