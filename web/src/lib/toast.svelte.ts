/** A button or link shown in a toast, for the obvious next step ("View"). */
export type ToastAction = { label: string; href: string } | { label: string; onclick: () => void };

/** Short notices at the bottom of the screen (errors from actions, confirmations). */
class Toasts {
  items = $state<{ id: number; text: string; error: boolean; action?: ToastAction }[]>([]);
  private next = 0;

  /** A toast with an action stays a little longer, so there is time to reach it. */
  show(text: string, error = false, action?: ToastAction) {
    const id = this.next++;
    this.items.push({ id, text, error, action });
    setTimeout(
      () => (this.items = this.items.filter((t) => t.id !== id)),
      error || action ? 6000 : 3000,
    );
  }

  dismiss(id: number) {
    this.items = this.items.filter((t) => t.id !== id);
  }

  error = (e: unknown) => {
    this.show(e instanceof Error ? e.message : String(e), true);
  };
}

export const toasts = new Toasts();
