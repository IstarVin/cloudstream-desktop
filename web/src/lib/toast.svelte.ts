/** A button or link shown in a toast, for the obvious next step ("View"). */
export type ToastAction = { label: string; href: string } | { label: string; onclick: () => void };

/** What a toast looks like beyond its text: a second line, and which icon leads it. */
export type ToastOptions = { detail?: string; icon?: "success" | "download" };

export type Toast = {
  id: number;
  text: string;
  detail?: string;
  icon: "success" | "download";
  error: boolean;
  action?: ToastAction;
  /** How long it stays, in ms (drives the countdown bar). */
  duration: number;
};

/** Short notices at the bottom of the screen (errors from actions, confirmations). */
class Toasts {
  items = $state<Toast[]>([]);
  private next = 0;
  private timers = new Map<number, { handle: ReturnType<typeof setTimeout>; due: number }>();
  private left = new Map<number, number>();

  /** A toast with an action stays a little longer, so there is time to reach it. */
  show(text: string, error = false, action?: ToastAction, opts: ToastOptions = {}) {
    const id = this.next++;
    const duration = error || action ? 6000 : 3000;
    this.items.push({
      id,
      text,
      detail: opts.detail,
      icon: opts.icon ?? "success",
      error,
      action,
      duration,
    });
    this.arm(id, duration);
  }

  private arm(id: number, ms: number) {
    this.timers.set(id, { handle: setTimeout(() => this.dismiss(id), ms), due: Date.now() + ms });
  }

  /** Holds a toast while the pointer or focus is on it, so it can't vanish under a click. */
  pause(id: number) {
    const t = this.timers.get(id);
    if (!t) return;
    clearTimeout(t.handle);
    this.timers.delete(id);
    this.left.set(id, Math.max(t.due - Date.now(), 1000));
  }

  resume(id: number) {
    const ms = this.left.get(id);
    if (ms === undefined) return;
    this.left.delete(id);
    this.arm(id, ms);
  }

  dismiss(id: number) {
    const t = this.timers.get(id);
    if (t) clearTimeout(t.handle);
    this.timers.delete(id);
    this.left.delete(id);
    this.items = this.items.filter((x) => x.id !== id);
  }

  error = (e: unknown) => {
    this.show(e instanceof Error ? e.message : String(e), true);
  };
}

export const toasts = new Toasts();
