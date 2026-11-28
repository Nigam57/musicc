// Neuma Listen Together server tests.
// Port of MetrolistGroup/metroserver (https://github.com/MetrolistGroup/metroserver),
// licensed under GPL-3.0. See LICENSE in this directory.
//
// Counts billed storage rows for a typical room-hour. Cloudflare bills the
// key-value API on SQLite-backed objects as rows read/written (one row per key
// in the hidden __cf_kv table), and setAlarm()/deleteAlarm() as one row written
// each: https://developers.cloudflare.com/durable-objects/platform/pricing/

import { runInDurableObject } from "cloudflare:test";
import { describe, expect, it } from "vitest";
import { Actions, MessageTypes as T } from "../src/constants";
import { Schemas } from "../src/proto";
import { advanceRoomClock, createRoom, joinRoom, roomStub, track } from "./helpers";

interface Counter {
  rows: number;
}

/** Wraps the room's storage so every billed row write is counted. */
async function countWrites(code: string): Promise<Counter> {
  const counter: Counter = { rows: 0 };
  await runInDurableObject(roomStub(code), (_instance, state) => {
    const storage = state.storage as unknown as Record<string, (...args: unknown[]) => unknown>;
    const wrap = (name: string, rows: (...args: unknown[]) => number) => {
      const original = storage[name]!.bind(storage);
      storage[name] = (...args: unknown[]) => {
        counter.rows += rows(...args);
        return original(...args);
      };
    };
    wrap("put", (a) => (typeof a === "string" ? 1 : Object.keys(a as object).length));
    wrap("delete", (a) => (Array.isArray(a) ? a.length : 1));
    wrap("setAlarm", () => 1);
    wrap("deleteAlarm", () => 1);
  });
  return counter;
}

describe("storage writes", () => {
  it("stays small for a typical room-hour", async () => {
    const host = await createRoom("Host");
    const guests = [await joinRoom(host, "G1"), await joinRoom(host, "G2"), await joinRoom(host, "G3")];
    const playlist = Array.from({ length: 20 }, (_, i) => track(`p${i}`, `Playlist track ${i}`));
    const all = [host.client, ...guests.map((g) => g.client)];
    const counter = await countWrites(host.code);

    const hostAction = async (payload: object) => {
      await host.client.send(T.PLAYBACK_ACTION, Schemas.PlaybackAction, payload);
      // Waiting for the broadcast proves the action was processed.
      await guests[0]!.client.next(T.SYNC_PLAYBACK);
    };

    let current = -1;
    let trackStartedAt = 0;
    for (let minute = 0; minute < 60; minute++) {
      if (minute % 4 === 0) {
        // What the app sends on a track change: change_track with the upcoming
        // queue, then a debounced sync_queue, guests buffer, host plays.
        current++;
        const upcoming = playlist.slice(current + 1);
        await hostAction({ action: Actions.CHANGE_TRACK, trackInfo: playlist[current], queue: upcoming });
        await hostAction({ action: Actions.SYNC_QUEUE, queue: upcoming });
        for (const g of guests) {
          await g.client.send(T.BUFFER_READY, Schemas.BufferReady, { trackId: playlist[current]!.id });
          await g.client.next(T.BUFFER_COMPLETE);
        }
        await hostAction({ action: Actions.PLAY, trackId: playlist[current]!.id, position: 0 });
        trackStartedAt = minute;
      } else {
        // 60 s anchor refresh while playing.
        await hostAction({ action: Actions.PLAY, trackId: playlist[current]!.id, position: (minute - trackStartedAt) * 60_000 });
      }
      if (minute % 5 === 0) {
        for (const client of all) {
          await client.send(T.PING, Schemas.Ping, { clientTime: minute + 1, sequence: minute + 1 });
          await client.next(T.PONG);
        }
      }
      await advanceRoomClock(host.code, 60_000);
    }
    expect(current).toBe(14);

    console.log(`storage rows written in one room-hour: ${counter.rows}`);
    expect(counter.rows).toBeLessThanOrEqual(ROWS_PER_ROOM_HOUR_BUDGET);
  });
});

/** First queue write (queue + room rows) plus one checkpoint per 15 minutes; v1.0.0 wrote 75. */
const ROWS_PER_ROOM_HOUR_BUDGET = 6;
