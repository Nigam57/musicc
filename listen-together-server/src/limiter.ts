// Neuma Listen Together server.
// Port of MetrolistGroup/metroserver (https://github.com/MetrolistGroup/metroserver),
// licensed under GPL-3.0. See LICENSE in this directory (allowRoomCreate in
// internal/server/server.go).
//
// One tiny object per client IP counts room creations in a fixed window, so the
// limit holds across every room object. Storage is wiped when the window ends.

import { DurableObject } from "cloudflare:workers";

interface Window {
  start: number;
  count: number;
}

export class CreateLimiter extends DurableObject<Env> {
  /** Records one room creation; returns false when `limit` creations already happened this window. */
  async hit(limit: number, windowMs: number): Promise<boolean> {
    const now = Date.now();
    let w = await this.ctx.storage.get<Window>("w");
    if (!w || now - w.start >= windowMs) w = { start: now, count: 0 };
    if (w.count >= limit) return false;
    w.count++;
    await this.ctx.storage.put("w", w);
    if (w.count === 1) await this.ctx.storage.setAlarm(w.start + windowMs);
    return true;
  }

  override async alarm(): Promise<void> {
    await this.ctx.storage.deleteAll();
  }
}
