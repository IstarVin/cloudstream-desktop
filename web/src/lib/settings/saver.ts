import type { Settings } from "../types";

/** How a [SettingsSaver] reads, shows and sends settings; the store backs it with the query cache and the API. */
export interface SettingsIO {
  read: () => Settings | undefined;
  show: (settings: Settings) => void;
  send: (patch: Partial<Settings>) => Promise<Settings>;
}

/**
 * Saves settings and shows each change at once. Patches still on their way are laid over the server's last answer, so a
 * control doesn't jump back while it saves, and returns to the stored value when a save fails.
 */
export class SettingsSaver {
  private pending: Partial<Settings>[] = [];
  private stored: Settings | undefined;
  private queue: Promise<unknown> = Promise.resolve();

  constructor(private readonly io: SettingsIO) {}

  get busy() {
    return this.pending.length > 0;
  }

  /** Rejects when the server refuses the change; what is shown has gone back by then. */
  async save(patch: Partial<Settings>): Promise<void> {
    if (!this.busy) this.stored = this.io.read();
    this.pending.push(patch);
    this.show();
    // One at a time: answers carry every setting, so an earlier one arriving late would undo a later change.
    const sent = this.queue.then(() => this.io.send(patch));
    this.queue = sent.catch(() => {});
    try {
      this.stored = await sent;
    } finally {
      this.pending.splice(this.pending.indexOf(patch), 1);
      this.show();
    }
  }

  private show() {
    if (this.stored) this.io.show(Object.assign({}, this.stored, ...this.pending));
  }
}
