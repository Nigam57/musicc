// Neuma Listen Together server.
// Port of MetrolistGroup/metroserver (https://github.com/MetrolistGroup/metroserver),
// licensed under GPL-3.0. See LICENSE in this directory (internal/server/validation.go).

import {
  MAX_ACTION_TRANSIT_COMPENSATION_MS,
  MAX_QUEUE_TRACKS,
  MAX_TRACK_ARTIST_LENGTH,
  MAX_TRACK_DURATION_MS,
  MAX_TRACK_ID_LENGTH,
  MAX_TRACK_TITLE_LENGTH,
  MAX_TRACK_URL_LENGTH,
  MAX_USERNAME_CHARS,
} from "./constants";
import type { TrackInfo } from "./proto";

// C0 controls except tab/newline/CR, plus DEL and C1 controls.
// eslint-disable-next-line no-control-regex
const CONTROL_EXCEPT_WHITESPACE = /[\u0000-\u0008\u000B\u000C\u000E-\u001F\u007F-\u009F]/g;
// eslint-disable-next-line no-control-regex
const ALL_CONTROL = /[\u0000-\u001F\u007F-\u009F]/g;

/** Cuts `s` to at most `max` UTF-16 units without splitting a surrogate pair. */
function cut(s: string, max: number): string {
  if (s.length <= max) return s;
  let end = max;
  const code = s.charCodeAt(end - 1);
  if (code >= 0xd800 && code <= 0xdbff) end--;
  return s.slice(0, end);
}

export function sanitizeString(s: string, max: number): string {
  return cut(s.replace(CONTROL_EXCEPT_WHITESPACE, "").trim(), max).trim();
}

/** Usernames: control characters stripped, trimmed, 1–32 characters (code points). */
export function sanitizeUsername(s: string): string {
  const cleaned = s.replace(ALL_CONTROL, "").trim();
  const chars = Array.from(cleaned);
  return (chars.length > MAX_USERNAME_CHARS ? chars.slice(0, MAX_USERNAME_CHARS).join("") : cleaned).trim();
}

/** Track IDs are opaque and compared byte-for-byte, so they are validated, never rewritten. */
export function validTrackId(id: string): boolean {
  if (!id || id.length > MAX_TRACK_ID_LENGTH) return false;
  for (let i = 0; i < id.length; i++) {
    const c = id.charCodeAt(i);
    if (c < 32 || c === 127) return false;
  }
  return true;
}

/** Returns a cleaned copy of `track`, or null when it has no usable ID. */
export function sanitizeTrack(track: TrackInfo | undefined | null): TrackInfo | null {
  if (!track || !validTrackId(track.id)) return null;
  const title = sanitizeString(track.title, MAX_TRACK_TITLE_LENGTH);
  let duration = Number.isFinite(track.duration) ? Math.trunc(track.duration) : 0;
  if (duration < 0) duration = 0;
  if (duration > MAX_TRACK_DURATION_MS) duration = MAX_TRACK_DURATION_MS;
  return {
    id: track.id,
    // A missing title must not freeze the room on the previous track.
    title: title || sanitizeString(track.id, MAX_TRACK_TITLE_LENGTH),
    artist: sanitizeString(track.artist, MAX_TRACK_ARTIST_LENGTH),
    album: sanitizeString(track.album, MAX_TRACK_ARTIST_LENGTH),
    duration,
    thumbnail: sanitizeString(track.thumbnail, MAX_TRACK_URL_LENGTH),
    suggestedBy: sanitizeUsername(track.suggestedBy),
  };
}

export function sanitizeQueue(queue: readonly TrackInfo[]): TrackInfo[] {
  const out: TrackInfo[] = [];
  for (const track of queue) {
    const clean = sanitizeTrack(track);
    if (!clean) continue;
    out.push(clean);
    if (out.length === MAX_QUEUE_TRACKS) break;
  }
  return out;
}

/** Estimated encoded size of a queue snapshot. */
export function queueWireSize(queue: readonly TrackInfo[]): number {
  let size = 0;
  for (const t of queue) {
    size += t.id.length + t.title.length + t.artist.length + t.album.length + t.thumbnail.length + t.suggestedBy.length + 32;
  }
  return size;
}

export function clampPosition(position: number): number {
  if (!Number.isFinite(position)) return 0;
  return Math.min(Math.max(Math.trunc(position), 0), MAX_TRACK_DURATION_MS);
}

/**
 * Advances a playing position by the time the action spent in transit, using the
 * host's server-clock capture timestamp. Future or ancient capture times come
 * from a miscalibrated clock and are ignored.
 */
export function compensateTransit(position: number, capturedAtServerTime: number, nowMs: number): number {
  if (capturedAtServerTime <= 0) return position;
  const elapsed = nowMs - capturedAtServerTime;
  if (elapsed <= 0 || elapsed > MAX_ACTION_TRANSIT_COMPENSATION_MS) return position;
  return position + elapsed;
}

export function livePosition(position: number, lastUpdate: number, isPlaying: boolean, nowMs: number): number {
  let pos = Math.max(position, 0);
  if (isPlaying && lastUpdate > 0) {
    const elapsed = nowMs - lastUpdate;
    if (elapsed > 0) pos += elapsed;
  }
  return Math.min(pos, MAX_TRACK_DURATION_MS);
}
