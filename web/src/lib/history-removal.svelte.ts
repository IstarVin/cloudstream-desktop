/** Removing a history entry deletes its progress for good, so the delete waits until Undo is no longer offered. */

type Entry = { provider: string; url: string; title: string };

export const entryKey = (e: Pick<Entry, "provider" | "url">) => JSON.stringify([e.provider, e.url]);

interface Io<T> {
  /** Shows the toast that offers Undo and returns its id. */
  toast: (entry: T, undo: () => void) => number;
  dismiss: (toast: number) => void;
  /** Deletes on the server; resolves once the history list no longer has the entry. */
  remove: (entry: T, unloading: boolean) => Promise<unknown>;
  failed: (error: unknown) => void;
}

export class HistoryRemovals<T extends Entry> {
  /** Keys of the entries to leave out of the list. */
  hidden = $state<string[]>([]);
  private waiting = new Map<string, { entry: T; toast: number }>();

  constructor(private io: Io<T>) {}

  hides(entry: T) {
    return this.hidden.includes(entryKey(entry));
  }

  add(entry: T) {
    const key = entryKey(entry);
    if (this.hidden.includes(key)) return;
    this.hidden.push(key);
    const toast = this.io.toast(entry, () => this.undo(key));
    this.waiting.set(key, { entry, toast });
  }

  private undo(key: string) {
    if (this.waiting.delete(key)) this.show(key);
  }

  /** A removal whose toast has gone, timed out or closed, can't be undone any more: delete it. */
  settle(openToasts: number[]) {
    for (const [key, { toast }] of this.waiting)
      if (!openToasts.includes(toast)) void this.commit(key);
  }

  /** Deletes everything still waiting, for when the page is left. */
  flush(unloading = false) {
    for (const [key, { toast }] of this.waiting) {
      void this.commit(key, unloading);
      this.io.dismiss(toast);
    }
  }

  /** Forgets what is waiting, for when the whole history is cleared anyway. */
  discard() {
    for (const [key, { toast }] of this.waiting) {
      this.waiting.delete(key);
      this.io.dismiss(toast);
      this.show(key);
    }
  }

  private async commit(key: string, unloading = false) {
    const pending = this.waiting.get(key);
    if (!pending) return;
    this.waiting.delete(key);
    try {
      await this.io.remove(pending.entry, unloading);
    } catch (error) {
      this.io.failed(error);
    } finally {
      this.show(key);
    }
  }

  private show(key: string) {
    this.hidden = this.hidden.filter((k) => k !== key);
  }
}
