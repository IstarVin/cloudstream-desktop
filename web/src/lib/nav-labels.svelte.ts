/** Scrolling this far down hides the tab names on a phone, and this far back up shows them. */
const HIDE_AFTER = 60;
const SHOW_AFTER = 12;

/** Whether the floating navigation shows only its icons, which leaves more of the page to see while reading on. */
export class NavLabels {
  hidden = $state(false);
  private last: number | null = null;
  /** How far the page went in one direction: positive is down. */
  private run = 0;

  /** Another page: its names show, and the jump to where it was left isn't the viewer scrolling. */
  reset() {
    this.hidden = false;
    this.last = null;
    this.run = 0;
  }

  /** `max` is the furthest the page scrolls; iOS bounces past it, and back again. */
  scrolled(y: number, max: number) {
    const at = Math.max(0, Math.min(y, max));
    const moved = this.last === null ? 0 : at - this.last;
    this.last = at;
    if (!moved) return;
    this.run = Math.sign(moved) === Math.sign(this.run) ? this.run + moved : moved;
    if (this.run >= HIDE_AFTER) this.hidden = true;
    else if (this.run <= -SHOW_AFTER || at === 0) this.hidden = false;
  }
}
