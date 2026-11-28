// Neuma Listen Together server.
// Port of MetrolistGroup/metroserver (https://github.com/MetrolistGroup/metroserver),
// licensed under GPL-3.0. See LICENSE in this directory. The room logic follows
// internal/server/{rooms,playback,lifecycle,hosts}.go, reshaped for one Durable
// Object per room with the WebSocket Hibernation API.

import { DurableObject } from "cloudflare:workers";
import { decodeEnvelope, encodeEnvelope, MessageTooLargeError } from "./codec";
import {
  Actions,
  BUFFER_BARRIER_TIMEOUT_MS,
  CHECKPOINT_INTERVAL_MS,
  CLOSE_KICKED,
  CLOSE_POLICY,
  CLOSE_REPLACED,
  CLOSE_ROOM_CLOSED,
  CLOSE_ROOM_NOT_FOUND,
  EMPTY_ROOM_TTL_MS,
  HOST_FAILOVER_MS,
  MAX_MEMBERS_PER_ROOM,
  MAX_MESSAGE_BYTES,
  MAX_MESSAGES_PER_WINDOW,
  MAX_NOTICES_PER_USER,
  MAX_PENDING_JOINS,
  MAX_PENDING_SUGGESTIONS,
  MAX_QUEUE_BYTES,
  MAX_QUEUE_TRACKS,
  MAX_RATE_STRIKES,
  MAX_REASON_LENGTH,
  MAX_SUGGESTIONS_PER_USER,
  MAX_TRACK_TITLE_LENGTH,
  MESSAGE_RATE_WINDOW_MS,
  MessageTypes as T,
  RECONNECT_GRACE_MS,
  ROOM_CREATE_WINDOW_MS,
  ROOM_CREATES_PER_IP,
  SERVER_VERSION,
  SYNC_RESPONSE_INTERVAL_MS,
} from "./constants";
import { decode, ProtoError, Schemas, type PlaybackActionPayload, type RoomState, type Schema, type TrackInfo } from "./proto";
import {
  clampPosition,
  compensateTransit,
  livePosition,
  queueWireSize,
  sanitizeQueue,
  sanitizeString,
  sanitizeTrack,
  sanitizeUsername,
} from "./sanitize";

/** Headers the Worker uses to tell the room object how a socket arrived. */
export const H_MODE = "X-Neuma-Mode";
export const H_CODE = "X-Neuma-Code";
export const H_IP = "X-Neuma-IP";
export const H_ERROR = "X-Neuma-Error";
export const H_ERROR_MESSAGE = "X-Neuma-Error-Message";
export const H_CLOSE = "X-Neuma-Close";

type SocketMode = "create" | "room" | "reject";
/** new: connected, not affiliated; pending: awaiting approval; member: in the room; gone: closed or replaced. */
type SocketStatus = "new" | "pending" | "member" | "gone";

/** Per-socket session, kept in the WebSocket attachment so it survives hibernation. */
interface SocketInfo {
  uid: string;
  code: string;
  mode: SocketMode;
  st: SocketStatus;
  name: string;
  ip: string;
  /**
   * Latest playback anchor (trimmed to fit the 2 KiB attachment limit). Every
   * connected member socket carries it, so a hibernated room recovers the anchor
   * from any socket instead of writing storage on every playback change.
   */
  pb?: Playback;
}

interface Member {
  userId: string;
  username: string;
  connected: boolean;
  joinedAt: number;
  connectedSince: number;
  lastSeen: number;
  /** SHA-256 (hex) of the session token; the token itself is never stored. */
  tokenHash: string;
}

interface Meta {
  code: string;
  createdAt: number;
  hostId: string;
  /** Original host while a failover deputy holds the seat; they reclaim it on reconnect. */
  ownerId: string;
  hostDisconnectedAt: number;
  /** When the last connected member went away (0 while anyone is connected). */
  emptySince: number;
  settings: { autoApprove: boolean };
  /** When the room row was last written; drives the playback checkpoint. */
  savedAt: number;
}

interface Playback {
  currentTrack: TrackInfo | null;
  isPlaying: boolean;
  position: number;
  /** Server time of the anchor. */
  lastUpdate: number;
  volume: number;
  revision: number;
  queueTitle: string;
  /**
   * Tracks of the stored queue already consumed by playback. Advancing the queue
   * (or receiving the same upcoming queue again) only moves this offset, so a
   * track change never rewrites the queue row.
   */
  queueStart: number;
}

interface Suggestion {
  id: string;
  fromUserId: string;
  fromUsername: string;
  track: TrackInfo;
  createdAt: number;
}

interface PendingJoin {
  userId: string;
  username: string;
  requestedAt: number;
}

/** A message kept for a disconnected member until they reconnect. */
interface Notice {
  type: string;
  data: Uint8Array;
}

interface PendingState {
  joins: Record<string, PendingJoin>;
  suggestions: Record<string, Suggestion>;
  notices: Record<string, Notice[]>;
}

interface RoomData {
  meta: Meta;
  members: Record<string, Member>;
  playback: Playback;
  queue: TrackInfo[];
  pending: PendingState;
}

/**
 * Storage layout. The key-value API on SQLite-backed objects is billed as rows
 * of its hidden __cf_kv table (one row per key) and setAlarm() is one row
 * written, so:
 * - "room": meta + members + pending + a playback checkpoint, written on
 *   membership/suggestion changes and at most every CHECKPOINT_INTERVAL_MS for
 *   playback-only changes;
 * - "queue": the upcoming queue, written only when its content really changes.
 * The live playback anchor rides in the socket attachments (see SocketInfo.pb).
 */
interface StoredRoom {
  meta: Meta;
  members: Record<string, Member>;
  pending: PendingState;
  playback: Playback;
}

/** Logical parts of the room a handler changed; flush() maps them to rows. */
type StorageKey = keyof RoomData;
const LEGACY_KEYS = ["meta", "members", "playback", "pending"];
/** Compact the stored queue once this many consumed tracks have accumulated. */
const QUEUE_COMPACT_THRESHOLD = 100;
/** Pessimistic (2 bytes per char) budget for the strings of the attachment anchor. */
const ATTACHMENT_STRING_BUDGET = 1100;

interface RateWindow {
  start: number;
  count: number;
  strikes: number;
}

interface Barrier {
  trackId: string;
  waiting: Set<string>;
  deadline: number;
}

function randomHex(bytes: number): string {
  const buf = crypto.getRandomValues(new Uint8Array(bytes));
  let out = "";
  for (const b of buf) out += b.toString(16).padStart(2, "0");
  return out;
}

async function sha256Hex(value: string): Promise<string> {
  const digest = new Uint8Array(await crypto.subtle.digest("SHA-256", new TextEncoder().encode(value)));
  let out = "";
  for (const b of digest) out += b.toString(16).padStart(2, "0");
  return out;
}

export class Room extends DurableObject<Env> {
  /** undefined: not loaded yet; null: no room in storage. */
  private room: RoomData | null | undefined;
  private readonly dirty = new Set<StorageKey>();
  private alarmAt: number | null | undefined;
  private barrier: Barrier | null = null;
  private readonly infoCache = new WeakMap<WebSocket, SocketInfo>();
  private readonly rate = new WeakMap<WebSocket, RateWindow>();
  private readonly lastSync = new WeakMap<WebSocket, number>();
  /** Test hook: added to Date.now() so tests can move time forward. */
  private clockSkewMs = 0;

  private now(): number {
    return Date.now() + this.clockSkewMs;
  }

  // -------------------------------------------------------------------------
  // Upgrade
  // -------------------------------------------------------------------------

  override async fetch(request: Request): Promise<Response> {
    if (request.headers.get("Upgrade")?.toLowerCase() !== "websocket") {
      return new Response("Expected a WebSocket upgrade", { status: 426 });
    }
    const mode = request.headers.get(H_MODE) as SocketMode | null;
    const code = request.headers.get(H_CODE) ?? "";
    const ip = request.headers.get(H_IP) ?? "";

    if (mode === "reject") {
      return this.rejectUpgrade(
        request.headers.get(H_ERROR) ?? "bad_request",
        request.headers.get(H_ERROR_MESSAGE) ?? "Bad request",
        Number(request.headers.get(H_CLOSE) ?? 1008),
      );
    }

    const room = await this.load();
    this.flush();
    if (mode === "create") {
      // The Worker retries with another code when this one is taken.
      if (room || this.ctx.getWebSockets().length > 0) return new Response(null, { status: 409 });
    } else if (mode === "room") {
      if (!room || Object.keys(room.members).length === 0) {
        return this.rejectUpgrade("room_not_found", "Room not found", CLOSE_ROOM_NOT_FOUND);
      }
    } else {
      return new Response("Bad request", { status: 400 });
    }

    const { 0: client, 1: server } = new WebSocketPair();
    const uid = `user_${this.now()}_${randomHex(4)}`;
    this.ctx.acceptWebSocket(server, [uid]);
    this.setInfo(server, { uid, code, mode, st: "new", name: "", ip });
    return new Response(null, { status: 101, webSocket: client });
  }

  /** Accepts the socket only to deliver a protobuf ERROR and close it. */
  private rejectUpgrade(code: string, message: string, closeCode: number): Response {
    const { 0: client, 1: server } = new WebSocketPair();
    this.ctx.acceptWebSocket(server, ["reject"]);
    this.setInfo(server, { uid: "", code: "", mode: "reject", st: "gone", name: "", ip: "" });
    try {
      server.send(encodeEnvelope(T.ERROR, Schemas.Error, { code, message }));
      server.close(closeCode, code);
    } catch {
      // Peer already gone.
    }
    return new Response(null, { status: 101, webSocket: client });
  }

  // -------------------------------------------------------------------------
  // Storage
  // -------------------------------------------------------------------------

  private async load(): Promise<RoomData | null> {
    if (this.room !== undefined) return this.room;
    const [values, alarm] = await Promise.all([this.ctx.storage.get(["room", "queue"]), this.ctx.storage.getAlarm()]);
    let stored = values.get("room") as StoredRoom | undefined;
    let queue = values.get("queue") as TrackInfo[] | undefined;
    let legacy = false;
    if (!stored) {
      // Rooms written by v1.0.0 used one key per part.
      const old = await this.ctx.storage.get([...LEGACY_KEYS, "queue"]);
      const meta = old.get("meta") as Meta | undefined;
      if (meta) {
        legacy = true;
        stored = {
          meta,
          members: (old.get("members") as Record<string, Member> | undefined) ?? {},
          pending: (old.get("pending") as PendingState | undefined) ?? { joins: {}, suggestions: {}, notices: {} },
          playback: old.get("playback") as Playback,
        };
        queue = old.get("queue") as TrackInfo[] | undefined;
      }
    }
    if (this.room !== undefined) return this.room;
    this.alarmAt = alarm;
    if (!stored) {
      this.room = null;
      return null;
    }
    stored.meta.savedAt ??= 0;
    const room: RoomData = { ...stored, queue: queue ?? [] };
    this.room = room;
    this.recoverPlayback(room);
    if (legacy) {
      this.save("meta", "queue");
      void this.ctx.storage.delete(LEGACY_KEYS);
    }
    this.reconcile(room);
    return room;
  }

  /** Adopts the newest playback anchor carried by any live socket (hibernation keeps attachments). */
  private recoverPlayback(room: RoomData): void {
    let best: Playback | null = null;
    for (const ws of this.ctx.getWebSockets()) {
      const pb = this.getInfo(ws).pb;
      if (pb && pb.revision > (best ?? room.playback).revision) best = pb;
    }
    if (!best) return;
    const stored = room.playback.currentTrack;
    // The attachment copy may be trimmed; prefer the full stored track info for the same track.
    const currentTrack = stored && best.currentTrack && stored.id === best.currentTrack.id ? stored : best.currentTrack;
    room.playback = { ...best, currentTrack, queueStart: Math.min(best.queueStart, room.queue.length) };
  }

  /**
   * After an eviction (not a hibernation) sockets are gone without close events;
   * mark members without a live socket as disconnected so the grace period runs.
   */
  private reconcile(room: RoomData): void {
    const liveMembers = new Set<string>();
    const livePending = new Set<string>();
    for (const ws of this.ctx.getWebSockets()) {
      const info = this.getInfo(ws);
      if (info.st === "member") liveMembers.add(info.uid);
      else if (info.st === "pending") livePending.add(info.uid);
    }
    const now = this.now();
    const dirty = new Set<StorageKey>();
    for (const m of Object.values(room.members)) {
      if (m.connected && !liveMembers.has(m.userId)) {
        m.connected = false;
        m.lastSeen = now;
        dirty.add("members");
        if (room.meta.hostId === m.userId && !room.meta.hostDisconnectedAt) {
          room.meta.hostDisconnectedAt = now;
          dirty.add("meta");
        }
      }
    }
    for (const id of Object.keys(room.pending.joins)) {
      if (!livePending.has(id)) {
        delete room.pending.joins[id];
        dirty.add("pending");
      }
    }
    if (dirty.size === 0) return;
    if (this.updateEmpty(room, now)) dirty.add("meta");
    this.save(...dirty);
    this.scheduleAlarm();
  }

  /** Marks parts of the room as changed; flush() writes them when the current event ends. */
  private save(...keys: StorageKey[]): void {
    for (const key of keys) this.dirty.add(key);
  }

  /**
   * Writes what the event changed, once: queue edits write "queue" plus "room",
   * membership changes write "room", and playback-only changes update the socket
   * attachments and checkpoint "room" at most every CHECKPOINT_INTERVAL_MS.
   */
  private flush(): void {
    const room = this.room;
    const dirty = this.dirty;
    if (!room || dirty.size === 0) {
      dirty.clear();
      return;
    }
    if (dirty.has("playback")) this.stampAnchor(room);
    const now = this.now();
    const structural = dirty.has("queue") || dirty.has("meta") || dirty.has("members") || dirty.has("pending");
    if (structural || now - room.meta.savedAt >= CHECKPOINT_INTERVAL_MS) {
      room.meta.savedAt = now;
      const row: StoredRoom = { meta: room.meta, members: room.members, pending: room.pending, playback: room.playback };
      const entries: Record<string, unknown> = { room: row };
      if (dirty.has("queue")) entries.queue = room.queue;
      void this.ctx.storage.put(entries);
    }
    dirty.clear();
  }

  /** Copies the playback anchor into every member socket's attachment. */
  private stampAnchor(room: RoomData): void {
    const pb = attachmentPlayback(room.playback);
    for (const ws of this.ctx.getWebSockets()) {
      const info = this.getInfo(ws);
      if (info.st === "member") this.setInfo(ws, { ...info, pb });
    }
  }

  private nextDeadline(room: RoomData): number | null {
    let next = Infinity;
    if (room.meta.emptySince) next = Math.min(next, room.meta.emptySince + EMPTY_ROOM_TTL_MS);
    for (const m of Object.values(room.members)) {
      if (!m.connected) next = Math.min(next, m.lastSeen + RECONNECT_GRACE_MS);
    }
    if (room.meta.hostId && room.meta.hostDisconnectedAt && this.pickDeputy(room)) {
      next = Math.min(next, room.meta.hostDisconnectedAt + HOST_FAILOVER_MS);
    }
    return Number.isFinite(next) ? next : null;
  }

  private scheduleAlarm(): void {
    const room = this.room;
    const next = room ? this.nextDeadline(room) : null;
    if (next === null) {
      if (this.alarmAt !== null) {
        void this.ctx.storage.deleteAlarm();
        this.alarmAt = null;
      }
      return;
    }
    const real = next - this.clockSkewMs;
    if (this.alarmAt !== real) {
      void this.ctx.storage.setAlarm(real);
      this.alarmAt = real;
    }
  }

  override async alarm(): Promise<void> {
    const room = await this.load();
    this.alarmAt = null;
    if (!room) {
      await this.ctx.storage.deleteAll();
      return;
    }
    const now = this.now();
    if (room.meta.emptySince && now >= room.meta.emptySince + EMPTY_ROOM_TTL_MS && !this.anyConnected(room)) {
      await this.destroy("Room is no longer available");
      return;
    }
    for (const m of Object.values(room.members)) {
      if (!m.connected && now >= m.lastSeen + RECONNECT_GRACE_MS) this.removeMember(room, m.userId);
    }
    if (room.meta.hostId && room.meta.hostDisconnectedAt && now >= room.meta.hostDisconnectedAt + HOST_FAILOVER_MS) {
      const deputy = this.pickDeputy(room);
      if (deputy) {
        if (!room.meta.ownerId) room.meta.ownerId = room.meta.hostId;
        this.assignHost(room, deputy.userId);
      }
    }
    if (this.barrier && now >= this.barrier.deadline) this.finishBarrier(room);
    if (Object.keys(room.members).length === 0 && !room.meta.emptySince) {
      room.meta.emptySince = now;
      this.save("meta");
    }
    this.scheduleAlarm();
    this.flush();
  }

  /** Deletes the room: tells anyone still attached, then wipes storage. */
  private async destroy(reason: string): Promise<void> {
    for (const ws of this.ctx.getWebSockets()) {
      const info = this.getInfo(ws);
      if (info.st === "gone") continue;
      if (info.st === "pending") this.send(ws, T.JOIN_REJECTED, Schemas.JoinRejected, { reason });
      else if (info.st === "member") this.send(ws, T.KICKED, Schemas.Kicked, { reason });
      this.closeSocket(ws, CLOSE_ROOM_CLOSED, "room closed");
    }
    this.room = null;
    this.barrier = null;
    this.dirty.clear();
    this.alarmAt = null;
    await this.ctx.storage.deleteAlarm();
    await this.ctx.storage.deleteAll();
  }

  // -------------------------------------------------------------------------
  // Sockets
  // -------------------------------------------------------------------------

  private getInfo(ws: WebSocket): SocketInfo {
    let info = this.infoCache.get(ws);
    if (!info) {
      info = (ws.deserializeAttachment() as SocketInfo | null) ?? {
        uid: "",
        code: "",
        mode: "reject",
        st: "gone",
        name: "",
        ip: "",
      };
      this.infoCache.set(ws, info);
    }
    return info;
  }

  private setInfo(ws: WebSocket, info: SocketInfo): void {
    this.infoCache.set(ws, info);
    try {
      ws.serializeAttachment(info);
    } catch (e) {
      // A closed socket keeps the in-memory copy; anything else (e.g. size) is a bug worth seeing.
      if (ws.readyState === WebSocket.OPEN) console.error("listen-together: serializeAttachment failed", e);
    }
  }

  /** Marks the socket gone (so its close event is ignored) and closes it. */
  private closeSocket(ws: WebSocket, code: number, reason: string): void {
    this.setInfo(ws, { ...this.getInfo(ws), st: "gone" });
    try {
      ws.close(code, reason);
    } catch {
      // Already closed.
    }
  }

  private socketOf(uid: string, status: SocketStatus = "member"): WebSocket | null {
    for (const ws of this.ctx.getWebSockets()) {
      const info = this.getInfo(ws);
      if (info.uid === uid && info.st === status) return ws;
    }
    return null;
  }

  private sendRaw(ws: WebSocket, bytes: Uint8Array): void {
    try {
      ws.send(bytes);
    } catch {
      // The close handler cleans up.
    }
  }

  private send(ws: WebSocket, type: string, schema: Schema, payload: object): void {
    this.sendRaw(ws, encodeEnvelope(type, schema, payload));
  }

  private error(ws: WebSocket, code: string, message: string): void {
    this.send(ws, T.ERROR, Schemas.Error, { code, message });
  }

  /** Sends one encoded message to every member socket except `exceptUid`. */
  private broadcast(type: string, schema: Schema, payload: object, exceptUid = ""): void {
    const bytes = encodeEnvelope(type, schema, payload);
    for (const ws of this.ctx.getWebSockets()) {
      const info = this.getInfo(ws);
      if (info.st === "member" && info.uid !== exceptUid) this.sendRaw(ws, bytes);
    }
  }

  /** Fixed-window limit per socket: ok, drop (over limit), or close (repeated abuse). */
  private checkRate(ws: WebSocket, now: number): "ok" | "drop" | "close" {
    let w = this.rate.get(ws);
    if (!w || now - w.start >= MESSAGE_RATE_WINDOW_MS) {
      const strikes = w && w.count > MAX_MESSAGES_PER_WINDOW ? w.strikes : 0;
      w = { start: now, count: 0, strikes };
      this.rate.set(ws, w);
    }
    w.count++;
    if (w.count <= MAX_MESSAGES_PER_WINDOW) return "ok";
    if (w.count === MAX_MESSAGES_PER_WINDOW + 1) {
      w.strikes++;
      this.error(ws, "rate_limited", "Too many messages; slow down");
      if (w.strikes >= MAX_RATE_STRIKES) return "close";
    }
    return "drop";
  }

  override async webSocketMessage(ws: WebSocket, message: string | ArrayBuffer): Promise<void> {
    const info = this.getInfo(ws);
    if (info.st === "gone") return;
    const receivedAt = this.now();
    const verdict = this.checkRate(ws, receivedAt);
    if (verdict === "close") {
      await this.socketGone(ws);
      this.flush();
      this.closeSocket(ws, CLOSE_POLICY, "rate limited");
      return;
    }
    if (verdict === "drop") return;
    // The barrier timeout is checked lazily instead of with an alarm: setting and
    // clearing an alarm on every track change would cost two storage writes, and
    // the host (anchor refresh every 60 s) or a guest message arrives soon anyway.
    if (this.barrier && this.room && receivedAt >= this.barrier.deadline) this.finishBarrier(this.room);
    if (typeof message === "string") {
      this.error(ws, "invalid_message", "Binary protobuf frames are required");
      return;
    }
    if (message.byteLength > MAX_MESSAGE_BYTES) {
      this.error(ws, "message_too_large", `Message exceeds ${MAX_MESSAGE_BYTES} bytes`);
      return;
    }
    let type: string;
    let payload: Uint8Array;
    try {
      ({ type, payload } = await decodeEnvelope(message));
    } catch (e) {
      if (e instanceof MessageTooLargeError) {
        this.error(ws, "message_too_large", `Message exceeds ${MAX_MESSAGE_BYTES} bytes after decompression`);
      } else {
        this.error(ws, "invalid_message", "Invalid message format");
      }
      return;
    }
    if (!type) {
      this.error(ws, "invalid_message", "Message type is required");
      return;
    }
    try {
      await this.dispatch(ws, info, type, payload, receivedAt);
    } catch (e) {
      if (e instanceof ProtoError) {
        this.error(ws, "invalid_payload", `Invalid ${type} payload`);
      } else {
        console.error("listen-together: handler failed", type, e);
        this.error(ws, "server_error", "Internal server error");
      }
    } finally {
      this.flush();
    }
  }

  override async webSocketClose(ws: WebSocket, code: number, reason: string): Promise<void> {
    await this.socketGone(ws);
    this.flush();
    try {
      ws.close(code >= 3000 && code <= 4999 ? code : 1000, reason);
    } catch {
      // Runtime already completed the close handshake.
    }
  }

  override async webSocketError(ws: WebSocket): Promise<void> {
    await this.socketGone(ws);
    this.flush();
  }

  /** Handles a socket that closed: pending requests are dropped, members start their grace period. */
  private async socketGone(ws: WebSocket): Promise<void> {
    const info = this.getInfo(ws);
    this.infoCache.set(ws, { ...info, st: "gone" });
    if (info.st !== "pending" && info.st !== "member") return;
    const room = await this.load();
    if (!room) return;
    if (info.st === "pending") {
      if (room.pending.joins[info.uid]) {
        delete room.pending.joins[info.uid];
        this.save("pending");
      }
      return;
    }
    const member = room.members[info.uid];
    if (!member || !member.connected) return;
    const now = this.now();
    member.connected = false;
    member.lastSeen = now;
    if (room.meta.hostId === info.uid) room.meta.hostDisconnectedAt = now;
    this.updateEmpty(room, now);
    this.save("members", "meta");
    this.broadcast(T.USER_DISCONNECTED, Schemas.UserDisconnected, { userId: info.uid, username: member.username }, info.uid);
    this.leaveBarrier(room, info.uid);
    this.scheduleAlarm();
  }

  // -------------------------------------------------------------------------
  // Room helpers
  // -------------------------------------------------------------------------

  private anyConnected(room: RoomData): boolean {
    for (const m of Object.values(room.members)) if (m.connected) return true;
    return false;
  }

  /** Updates meta.emptySince; returns whether it changed. */
  private updateEmpty(room: RoomData, now: number): boolean {
    const connected = this.anyConnected(room);
    if (!connected && !room.meta.emptySince) {
      room.meta.emptySince = now;
      return true;
    }
    if (connected && room.meta.emptySince) {
      room.meta.emptySince = 0;
      return true;
    }
    return false;
  }

  /** The longest-connected member other than the current host. */
  private pickDeputy(room: RoomData): Member | null {
    let best: Member | null = null;
    for (const m of Object.values(room.members)) {
      if (!m.connected || m.userId === room.meta.hostId) continue;
      if (!best || m.connectedSince < best.connectedSince || (m.connectedSince === best.connectedSince && m.userId < best.userId)) {
        best = m;
      }
    }
    return best;
  }

  /** Makes `uid` the host ("" for none), announces it and replays the pending work the new host has not seen. */
  private assignHost(room: RoomData, uid: string, announceExcept = ""): void {
    const previous = room.meta.hostId;
    room.meta.hostId = uid;
    room.meta.hostDisconnectedAt = 0;
    this.save("meta");
    if (!uid) return;
    if (uid !== previous) {
      this.broadcast(
        T.HOST_CHANGED,
        Schemas.HostChanged,
        { newHostId: uid, newHostName: room.members[uid]?.username ?? "" },
        announceExcept,
      );
    }
    this.replayHostWork(room, uid);
  }

  private replayHostWork(room: RoomData, uid: string): void {
    const host = this.socketOf(uid);
    if (!host) return;
    for (const join of Object.values(room.pending.joins)) {
      if (this.socketOf(join.userId, "pending")) {
        this.send(host, T.JOIN_REQUEST, Schemas.JoinRequest, { userId: join.userId, username: join.username });
      }
    }
    for (const s of Object.values(room.pending.suggestions)) {
      this.send(host, T.SUGGESTION_RECEIVED, Schemas.SuggestionReceived, {
        suggestionId: s.id,
        fromUserId: s.fromUserId,
        fromUsername: s.fromUsername,
        trackInfo: s.track,
      });
    }
  }

  /** Removes a member for good (left, kicked or session expired) and hands off the host seat if needed. */
  private removeMember(room: RoomData, uid: string): void {
    const member = room.members[uid];
    if (!member) return;
    delete room.members[uid];
    for (const [id, s] of Object.entries(room.pending.suggestions)) {
      if (s.fromUserId === uid) delete room.pending.suggestions[id];
    }
    delete room.pending.notices[uid];
    if (room.meta.ownerId === uid) room.meta.ownerId = "";
    this.updateEmpty(room, this.now());
    this.save("members", "pending", "meta");
    this.broadcast(T.USER_LEFT, Schemas.UserLeft, { userId: uid, username: member.username }, uid);
    if (room.meta.hostId === uid) this.assignHost(room, this.pickDeputy(room)?.userId ?? "");
    this.leaveBarrier(room, uid);
  }

  private queueOf(room: RoomData): TrackInfo[] {
    const start = room.playback.queueStart;
    return start > 0 ? room.queue.slice(start) : room.queue;
  }

  /**
   * Replaces the upcoming queue. The app resends the whole upcoming queue on
   * every track change; when it is a suffix of the stored queue only the offset
   * moves and the queue row is not rewritten.
   */
  private setQueue(room: RoomData, queue: TrackInfo[], dirty: Set<StorageKey>): void {
    dirty.add("playback");
    const offset = room.queue.length - queue.length;
    if (offset >= 0 && sameTracks(room.queue, offset, queue)) {
      room.playback.queueStart = offset;
      return;
    }
    room.queue = queue;
    room.playback.queueStart = 0;
    dirty.add("queue");
  }

  /** Consumes the queue up to and including trackId; an unqueued track leaves it as is. */
  private advanceQueue(room: RoomData, trackId: string, dirty: Set<StorageKey>): void {
    const start = room.playback.queueStart;
    for (let i = start; i < room.queue.length; i++) {
      if (room.queue[i]!.id !== trackId) continue;
      room.playback.queueStart = i + 1;
      if (room.playback.queueStart >= QUEUE_COMPACT_THRESHOLD) {
        room.queue = room.queue.slice(room.playback.queueStart);
        room.playback.queueStart = 0;
        dirty.add("queue");
      }
      return;
    }
  }

  /**
   * Revisions are monotonic across evictions without persisting every bump: a
   * revision is never below the current server time in ms.
   */
  private bumpRevision(room: RoomData, now: number): number {
    room.playback.revision = Math.max(room.playback.revision + 1, now);
    return room.playback.revision;
  }

  private liveState(room: RoomData, now: number): RoomState {
    const pb = room.playback;
    return {
      roomCode: room.meta.code,
      hostId: room.meta.hostId,
      users: Object.values(room.members).map((m) => ({
        userId: m.userId,
        username: m.username,
        isHost: m.userId === room.meta.hostId,
        isConnected: m.connected,
      })),
      currentTrack: pb.currentTrack ?? undefined,
      isPlaying: pb.isPlaying,
      position: livePosition(pb.position, pb.lastUpdate, pb.isPlaying, now),
      lastUpdate: now,
      volume: pb.volume,
      queue: this.queueOf(room),
      revision: pb.revision,
    };
  }

  private notify(room: RoomData, uid: string, type: string, schema: Schema, payload: object): void {
    const ws = this.socketOf(uid);
    if (ws) {
      this.send(ws, type, schema, payload);
      return;
    }
    const member = room.members[uid];
    if (!member) return;
    const list = (room.pending.notices[uid] ??= []);
    if (list.length < MAX_NOTICES_PER_USER) {
      list.push({ type, data: encodeEnvelope(type, schema, payload) });
      this.save("pending");
    }
  }

  // -------------------------------------------------------------------------
  // Buffer barrier
  // -------------------------------------------------------------------------

  private startBarrier(room: RoomData, trackId: string, now: number): void {
    const waiting = new Set<string>();
    for (const m of Object.values(room.members)) {
      if (m.connected && m.userId !== room.meta.hostId) waiting.add(m.userId);
    }
    if (waiting.size === 0) {
      this.barrier = null;
      return;
    }
    this.barrier = { trackId, waiting, deadline: now + BUFFER_BARRIER_TIMEOUT_MS };
    this.broadcast(T.BUFFER_WAIT, Schemas.BufferWait, { trackId, waitingFor: [...waiting] });
  }

  private leaveBarrier(room: RoomData, uid: string): void {
    const barrier = this.barrier;
    if (!barrier || !barrier.waiting.delete(uid)) return;
    if (barrier.waiting.size === 0) this.finishBarrier(room);
  }

  /** Ends the barrier: everyone still waiting (on timeout) and the host learn it is complete. */
  private finishBarrier(room: RoomData): void {
    const barrier = this.barrier;
    if (!barrier) return;
    this.barrier = null;
    const bytes = encodeEnvelope(T.BUFFER_COMPLETE, Schemas.BufferComplete, { trackId: barrier.trackId });
    for (const ws of this.ctx.getWebSockets()) {
      const info = this.getInfo(ws);
      if (info.st === "member" && (info.uid === room.meta.hostId || barrier.waiting.has(info.uid))) this.sendRaw(ws, bytes);
    }
  }

  // -------------------------------------------------------------------------
  // Dispatch
  // -------------------------------------------------------------------------

  private async dispatch(ws: WebSocket, info: SocketInfo, type: string, payload: Uint8Array, receivedAt: number): Promise<void> {
    switch (type) {
      case T.PING: {
        // Hot path: no storage access.
        const p = decode<{ clientTime: number; sequence: number }>(Schemas.Ping, payload);
        this.send(ws, T.PONG, Schemas.Pong, {
          clientTime: p.clientTime,
          serverReceiveTime: receivedAt,
          serverSendTime: this.now(),
          sequence: p.sequence,
        });
        return;
      }
      case T.CLIENT_CAPABILITIES:
        this.send(ws, T.SERVER_CAPABILITIES, Schemas.ServerCapabilities, {
          supportsProtobuf: true,
          supportsCompression: true,
          serverVersion: SERVER_VERSION,
        });
        return;
      case T.CREATE_ROOM:
        return this.handleCreateRoom(ws, info, payload);
      case T.JOIN_ROOM:
        return this.handleJoinRoom(ws, info, payload);
      case T.RECONNECT:
        return this.handleReconnect(ws, info, payload);
      case T.LEAVE_ROOM:
        return this.handleLeave(ws, info);
    }

    const room = await this.load();
    if (!room || info.st !== "member" || !room.members[info.uid]) {
      this.error(ws, "not_in_room", "You are not in a room");
      return;
    }
    const isHost = room.meta.hostId === info.uid;
    switch (type) {
      case T.PLAYBACK_ACTION:
        if (!isHost) return this.error(ws, "not_host", "Only the host can control playback");
        return this.handlePlaybackAction(ws, room, info, payload);
      case T.BUFFER_READY:
        return this.handleBufferReady(ws, room, info, isHost, payload);
      case T.REQUEST_SYNC:
        return this.handleRequestSync(ws, room);
      case T.APPROVE_JOIN:
        if (!isHost) return this.error(ws, "not_host", "Only the host can approve join requests");
        return this.handleApproveJoin(ws, room, payload);
      case T.REJECT_JOIN:
        if (!isHost) return this.error(ws, "not_host", "Only the host can reject join requests");
        return this.handleRejectJoin(ws, room, payload);
      case T.KICK_USER:
        if (!isHost) return this.error(ws, "not_host", "Only the host can kick users");
        return this.handleKick(ws, room, info, payload);
      case T.TRANSFER_HOST:
        if (!isHost) return this.error(ws, "not_host", "Only the host can transfer ownership");
        return this.handleTransferHost(ws, room, info, payload);
      case T.SUGGEST_TRACK:
        return this.handleSuggestTrack(ws, room, info, isHost, payload);
      case T.APPROVE_SUGGESTION:
        if (!isHost) return this.error(ws, "not_host", "Only the host can approve suggestions");
        return this.handleApproveSuggestion(ws, room, payload);
      case T.REJECT_SUGGESTION:
        if (!isHost) return this.error(ws, "not_host", "Only the host can reject suggestions");
        return this.handleRejectSuggestion(ws, room, payload);
      default:
        // New message types (chat, reactions, ...) slot in here.
        this.error(ws, "unknown_message_type", `Unknown message type: ${type}`);
    }
  }

  // -------------------------------------------------------------------------
  // Membership
  // -------------------------------------------------------------------------

  private async handleCreateRoom(ws: WebSocket, info: SocketInfo, payload: Uint8Array): Promise<void> {
    const p = decode<{ username: string }>(Schemas.CreateRoom, payload);
    if (info.mode !== "create") {
      return this.error(ws, "bad_request", "Open the socket with ?create=1 to create a room");
    }
    if (info.st !== "new") return this.error(ws, "already_in_room", "You are already in a room");
    if (!p.username) return this.error(ws, "missing_username", "Username is required");
    const username = sanitizeUsername(p.username);
    if (!username) return this.error(ws, "invalid_username", "Username is invalid");
    if (await this.load()) return this.error(ws, "already_in_room", "This room already exists");

    const limiter = this.env.LIMITER.get(this.env.LIMITER.idFromName(info.ip || "unknown"));
    const allowed = await limiter.hit(ROOM_CREATES_PER_IP, ROOM_CREATE_WINDOW_MS);
    if (!allowed) {
      return this.error(ws, "rate_limited", "Too many rooms created from this network; try again later");
    }
    const sessionToken = randomHex(32);
    const tokenHash = await sha256Hex(sessionToken);
    // Re-check after the awaits above, which let other events run.
    if (this.room || this.getInfo(ws).st !== "new") return;

    const now = this.now();
    this.room = {
      meta: {
        code: info.code,
        createdAt: now,
        hostId: info.uid,
        ownerId: "",
        hostDisconnectedAt: 0,
        emptySince: 0,
        settings: { autoApprove: false },
        savedAt: 0,
      },
      members: {
        [info.uid]: {
          userId: info.uid,
          username,
          connected: true,
          joinedAt: now,
          connectedSince: now,
          lastSeen: now,
          tokenHash,
        },
      },
      playback: {
        currentTrack: null,
        isPlaying: false,
        position: 0,
        lastUpdate: now,
        volume: 1,
        revision: 0,
        queueTitle: "",
        queueStart: 0,
      },
      queue: [],
      pending: { joins: {}, suggestions: {}, notices: {} },
    };
    this.save("meta", "members", "pending", "playback");
    this.setInfo(ws, { ...info, st: "member", name: username });
    this.send(ws, T.ROOM_CREATED, Schemas.RoomCreated, { roomCode: info.code, userId: info.uid, sessionToken });
  }

  private async handleJoinRoom(ws: WebSocket, info: SocketInfo, payload: Uint8Array): Promise<void> {
    const p = decode<{ roomCode: string; username: string }>(Schemas.JoinRoom, payload);
    if (info.mode !== "room") {
      return this.error(ws, "bad_request", "Open the socket with ?room=CODE to join a room");
    }
    if (info.st === "member") return this.error(ws, "already_in_room", "You are already in this room");
    if (info.st === "pending") return this.error(ws, "already_pending", "Your join request is already pending");
    if (!p.username) return this.error(ws, "missing_username", "Username is required");
    const username = sanitizeUsername(p.username);
    if (!username) return this.error(ws, "invalid_username", "Username is invalid");
    const code = p.roomCode.trim().toUpperCase();
    if (code && code !== info.code) return this.error(ws, "room_not_found", "Room not found");

    const room = await this.load();
    if (!room || Object.keys(room.members).length === 0) {
      this.error(ws, "room_not_found", "Room not found");
      this.closeSocket(ws, CLOSE_ROOM_NOT_FOUND, "room_not_found");
      return;
    }
    if (room.members[info.uid]) return this.error(ws, "already_in_room", "You are already in this room");
    if (Object.keys(room.members).length >= MAX_MEMBERS_PER_ROOM) return this.error(ws, "room_full", "Room is full");
    if (Object.keys(room.pending.joins).length >= MAX_PENDING_JOINS) {
      return this.error(ws, "too_many_pending", "Too many pending join requests");
    }

    this.setInfo(ws, { ...info, st: "pending", name: username });
    if (room.meta.settings.autoApprove) {
      await this.admit(room, ws, info.uid, username);
      return;
    }
    room.pending.joins[info.uid] = { userId: info.uid, username, requestedAt: this.now() };
    this.save("pending");
    // A disconnected host gets the request replayed when it returns or is replaced.
    const host = room.meta.hostId && !room.meta.hostDisconnectedAt ? this.socketOf(room.meta.hostId) : null;
    if (host) this.send(host, T.JOIN_REQUEST, Schemas.JoinRequest, { userId: info.uid, username });
  }

  /** Turns a pending socket into a member and tells everyone. */
  private async admit(room: RoomData, ws: WebSocket, uid: string, username: string): Promise<void> {
    const sessionToken = randomHex(32);
    const tokenHash = await sha256Hex(sessionToken);
    const info = this.getInfo(ws);
    if (this.room !== room || info.st !== "pending" || room.members[uid]) return;
    const now = this.now();
    room.members[uid] = { userId: uid, username, connected: true, joinedAt: now, connectedSince: now, lastSeen: now, tokenHash };
    delete room.pending.joins[uid];
    this.updateEmpty(room, now);
    this.setInfo(ws, { ...info, st: "member", name: username });
    this.save("members", "pending", "meta", "playback");
    this.send(ws, T.JOIN_APPROVED, Schemas.JoinApproved, {
      roomCode: room.meta.code,
      userId: uid,
      sessionToken,
      state: this.liveState(room, now),
    });
    this.broadcast(T.USER_JOINED, Schemas.UserJoined, { userId: uid, username }, uid);
    this.scheduleAlarm();
  }

  private async handleApproveJoin(ws: WebSocket, room: RoomData, payload: Uint8Array): Promise<void> {
    const p = decode<{ userId: string }>(Schemas.ApproveJoin, payload);
    if (!p.userId) return this.error(ws, "missing_user_id", "User ID is required");
    const join = room.pending.joins[p.userId];
    if (!join) return this.error(ws, "join_request_not_found", "Join request not found");
    const joiner = this.socketOf(p.userId, "pending");
    if (!joiner) {
      delete room.pending.joins[p.userId];
      this.save("pending");
      return this.error(ws, "user_disconnected", "User has disconnected");
    }
    if (Object.keys(room.members).length >= MAX_MEMBERS_PER_ROOM) return this.error(ws, "room_full", "Room is full");
    await this.admit(room, joiner, join.userId, join.username);
  }

  private handleRejectJoin(ws: WebSocket, room: RoomData, payload: Uint8Array): void {
    const p = decode<{ userId: string; reason: string }>(Schemas.RejectJoin, payload);
    if (!p.userId) return this.error(ws, "missing_user_id", "User ID is required");
    if (!room.pending.joins[p.userId]) return this.error(ws, "join_request_not_found", "Join request not found");
    const reason = sanitizeString(p.reason, MAX_REASON_LENGTH) || "Join request rejected by host";
    delete room.pending.joins[p.userId];
    this.save("pending");
    const joiner = this.socketOf(p.userId, "pending");
    if (joiner) {
      this.send(joiner, T.JOIN_REJECTED, Schemas.JoinRejected, { reason });
      this.setInfo(joiner, { ...this.getInfo(joiner), st: "new" });
    }
  }

  private async handleLeave(ws: WebSocket, info: SocketInfo): Promise<void> {
    if (info.st !== "pending" && info.st !== "member") return;
    const room = await this.load();
    // A fresh ID makes a delayed approval of a cancelled request miss.
    this.setInfo(ws, { ...info, st: "new", uid: `user_${this.now()}_${randomHex(4)}` });
    if (!room) return;
    if (info.st === "pending") {
      if (room.pending.joins[info.uid]) {
        delete room.pending.joins[info.uid];
        this.save("pending");
      }
      return;
    }
    this.removeMember(room, info.uid);
    this.scheduleAlarm();
  }

  private async handleReconnect(ws: WebSocket, info: SocketInfo, payload: Uint8Array): Promise<void> {
    const p = decode<{ sessionToken: string }>(Schemas.Reconnect, payload);
    if (!p.sessionToken) return this.error(ws, "missing_session_token", "Session token is required");
    if (info.st === "member") return this.error(ws, "already_in_room", "Leave the current room before reconnecting");
    if (info.st === "pending") {
      return this.error(ws, "already_pending", "Cancel the pending join request before reconnecting");
    }
    if (info.mode !== "room") return this.error(ws, "bad_request", "Open the socket with ?room=CODE to reconnect");
    const hash = await sha256Hex(p.sessionToken);
    const room = await this.load();
    if (!room) {
      this.error(ws, "room_not_found", "Room no longer exists");
      this.closeSocket(ws, CLOSE_ROOM_NOT_FOUND, "room_not_found");
      return;
    }
    if (this.getInfo(ws).st !== "new") return;
    const member = Object.values(room.members).find((m) => m.tokenHash === hash);
    if (!member) return this.error(ws, "session_not_found", "Session not found or expired");
    const now = this.now();
    if (!member.connected && now > member.lastSeen + RECONNECT_GRACE_MS) {
      this.removeMember(room, member.userId);
      this.scheduleAlarm();
      return this.error(ws, "session_expired", "Session has expired");
    }
    const uid = member.userId;
    const wasConnected = member.connected;
    if (wasConnected) {
      // A client that switched networks resumes before the old socket times out.
      const old = this.socketOf(uid);
      if (old && old !== ws) this.closeSocket(old, CLOSE_REPLACED, "replaced by a new connection");
    }
    member.connected = true;
    member.connectedSince = now;
    member.lastSeen = now;
    this.setInfo(ws, { ...info, uid, st: "member", name: member.username });
    this.updateEmpty(room, now);
    this.save("members", "meta", "playback");

    // The seat is still theirs, failover gave it to a deputy they now take back,
    // or the room has no host at all.
    let becameHost = false;
    let announce = false;
    if (room.meta.hostId === uid || room.meta.ownerId === uid || !room.meta.hostId) {
      if (room.meta.ownerId === uid) room.meta.ownerId = "";
      announce = room.meta.hostId !== uid;
      room.meta.hostId = uid;
      room.meta.hostDisconnectedAt = 0;
      this.save("meta");
      becameHost = true;
    }

    this.send(ws, T.RECONNECTED, Schemas.Reconnected, {
      roomCode: room.meta.code,
      userId: uid,
      state: this.liveState(room, now),
      isHost: room.meta.hostId === uid,
    });
    const notices = room.pending.notices[uid];
    if (notices) {
      for (const n of notices) this.sendRaw(ws, n.data);
      delete room.pending.notices[uid];
      this.save("pending");
    }
    this.broadcast(T.USER_RECONNECTED, Schemas.UserReconnected, { userId: uid, username: member.username }, uid);
    if (announce) {
      this.broadcast(T.HOST_CHANGED, Schemas.HostChanged, { newHostId: uid, newHostName: member.username }, uid);
    }
    if (becameHost) this.replayHostWork(room, uid);
    this.scheduleAlarm();
  }

  private handleKick(ws: WebSocket, room: RoomData, info: SocketInfo, payload: Uint8Array): void {
    const p = decode<{ userId: string; reason: string }>(Schemas.KickUser, payload);
    if (!p.userId) return this.error(ws, "missing_user_id", "User ID is required");
    if (p.userId === info.uid) return this.error(ws, "cannot_kick_self", "You cannot kick yourself");
    if (!room.members[p.userId]) return this.error(ws, "user_not_found", "User not found in room");
    const reason = sanitizeString(p.reason, MAX_REASON_LENGTH) || "You have been kicked from the room";
    const target = this.socketOf(p.userId);
    if (target) {
      this.send(target, T.KICKED, Schemas.Kicked, { reason });
      this.closeSocket(target, CLOSE_KICKED, "kicked");
    }
    this.removeMember(room, p.userId);
    this.scheduleAlarm();
  }

  private handleTransferHost(ws: WebSocket, room: RoomData, info: SocketInfo, payload: Uint8Array): void {
    const p = decode<{ newHostId: string }>(Schemas.TransferHost, payload);
    if (!p.newHostId) return this.error(ws, "missing_user_id", "New host user ID is required");
    if (p.newHostId === info.uid) return this.error(ws, "cannot_transfer_to_self", "You are already the host");
    if (!room.members[p.newHostId]?.connected || !this.socketOf(p.newHostId)) {
      return this.error(ws, "user_not_found", "Target user not found in room");
    }
    // An explicit hand-off replaces any owner waiting to reclaim after failover.
    room.meta.ownerId = "";
    this.assignHost(room, p.newHostId);
    this.scheduleAlarm();
  }

  // -------------------------------------------------------------------------
  // Playback
  // -------------------------------------------------------------------------

  private handlePlaybackAction(ws: WebSocket, room: RoomData, info: SocketInfo, payload: Uint8Array): void {
    const p = decode<PlaybackActionPayload>(Schemas.PlaybackAction, payload);
    if (!p.action) return this.error(ws, "missing_action", "Action is required");
    p.queueTitle = sanitizeString(p.queueTitle, MAX_TRACK_TITLE_LENGTH);
    const pb = room.playback;
    const now = this.now();
    const dirty = new Set<StorageKey>(["playback"]);
    let queueChanged = false;
    let barrierTrack: string | null = null;

    const checkTrack = (): boolean => {
      if (!pb.currentTrack) return true;
      if (!p.trackId) {
        p.trackId = pb.currentTrack.id;
        return true;
      }
      if (p.trackId !== pb.currentTrack.id) {
        this.error(ws, "stale_track", "Playback action targets a stale track");
        return false;
      }
      return true;
    };

    switch (p.action) {
      case Actions.PLAY: {
        if (!pb.currentTrack) return this.error(ws, "no_track", "Cannot play without a track");
        if (p.position < 0) return this.error(ws, "invalid_position", "Position cannot be negative");
        if (!checkTrack()) return;
        const position = clampPosition(compensateTransit(p.position, p.capturedAtServerTime, now));
        pb.isPlaying = true;
        pb.position = position;
        pb.lastUpdate = now;
        p.position = position;
        break;
      }
      case Actions.PAUSE: {
        if (p.position < 0) return this.error(ws, "invalid_position", "Position cannot be negative");
        if (!checkTrack()) return;
        p.position = clampPosition(p.position);
        pb.isPlaying = false;
        pb.position = p.position;
        pb.lastUpdate = now;
        break;
      }
      case Actions.SEEK: {
        if (p.position < 0) return this.error(ws, "invalid_position", "Position cannot be negative");
        if (!checkTrack()) return;
        const position = pb.isPlaying ? compensateTransit(p.position, p.capturedAtServerTime, now) : p.position;
        p.position = clampPosition(position);
        pb.position = p.position;
        pb.lastUpdate = now;
        break;
      }
      case Actions.CHANGE_TRACK: {
        if (!p.trackInfo) return this.error(ws, "missing_track_info", "Track info is required for track change");
        const track = sanitizeTrack(p.trackInfo);
        if (!track) return this.error(ws, "invalid_track_info", "Track must have ID and title");
        if (p.queue.length > 0) {
          const queue = sanitizeQueue(p.queue);
          if (queueWireSize(queue) > MAX_QUEUE_BYTES) return this.error(ws, "queue_too_large", "Queue is too large");
          this.setQueue(room, queue, dirty);
          pb.queueTitle = p.queueTitle;
        } else {
          this.advanceQueue(room, track.id, dirty);
        }
        pb.currentTrack = track;
        pb.position = 0;
        pb.isPlaying = false;
        pb.lastUpdate = now;
        p.trackInfo = track;
        p.trackId = track.id;
        p.position = 0;
        queueChanged = true;
        barrierTrack = track.id;
        break;
      }
      case Actions.SKIP_NEXT:
      case Actions.SKIP_PREV:
        // The host's media transition produces the canonical change_track event.
        return;
      case Actions.QUEUE_ADD: {
        if (!p.trackInfo) return this.error(ws, "missing_track_info", "Track info is required for queue add");
        const track = sanitizeTrack(p.trackInfo);
        if (!track) return this.error(ws, "invalid_track_info", "Track must have ID and title");
        const queue = this.queueOf(room);
        if (queue.length >= MAX_QUEUE_TRACKS) return this.error(ws, "queue_full", "Queue is full");
        if (pb.currentTrack?.id === track.id || queue.some((t) => t.id === track.id)) {
          return this.error(ws, "duplicate_track", "Track is already playing or queued");
        }
        const next = p.insertNext ? [track, ...queue] : [...queue, track];
        if (queueWireSize(next) > MAX_QUEUE_BYTES) return this.error(ws, "queue_too_large", "Queue is too large");
        this.setQueue(room, next, dirty);
        p.trackInfo = track;
        queueChanged = true;
        break;
      }
      case Actions.QUEUE_REMOVE: {
        if (!p.trackId) return this.error(ws, "missing_track_id", "Track ID is required for queue remove");
        this.setQueue(
          room,
          this.queueOf(room).filter((t) => t.id !== p.trackId),
          dirty,
        );
        queueChanged = true;
        break;
      }
      case Actions.QUEUE_CLEAR:
        this.setQueue(room, [], dirty);
        queueChanged = true;
        break;
      case Actions.SYNC_QUEUE: {
        const queue = sanitizeQueue(p.queue);
        if (queueWireSize(queue) > MAX_QUEUE_BYTES) return this.error(ws, "queue_too_large", "Queue is too large");
        this.setQueue(room, queue, dirty);
        pb.queueTitle = p.queueTitle;
        queueChanged = true;
        break;
      }
      case Actions.SET_VOLUME:
        if (!Number.isFinite(p.volume) || p.volume < 0 || p.volume > 1) {
          return this.error(ws, "invalid_volume", "Volume must be between 0 and 1");
        }
        pb.volume = p.volume;
        break;
      default:
        return this.error(ws, "unknown_action", `Unknown action: ${p.action}`);
    }

    if (queueChanged) p.queue = this.queueOf(room);
    p.revision = this.bumpRevision(room, now);
    p.serverTime = now;
    // The position is already compensated; forwarding the capture time would
    // invite clients to compensate twice.
    p.capturedAtServerTime = 0;
    p.queueTitle = pb.queueTitle;
    this.save(...dirty);
    this.broadcast(T.SYNC_PLAYBACK, Schemas.PlaybackAction, p, info.uid);
    if (barrierTrack) this.startBarrier(room, barrierTrack, now);
  }

  private handleBufferReady(ws: WebSocket, room: RoomData, info: SocketInfo, isHost: boolean, payload: Uint8Array): void {
    const p = decode<{ trackId: string }>(Schemas.BufferReady, payload);
    if (!p.trackId) return this.error(ws, "missing_track_id", "Track ID is required");
    const pb = room.playback;
    if (!pb.currentTrack || p.trackId !== pb.currentTrack.id) {
      return this.error(ws, "stale_track", "Buffer readiness targets a stale track");
    }
    const now = this.now();
    // The host is the timeline; steering it to the server's projection would pull
    // it back to where it was when the track started.
    if (!isHost) {
      const position = livePosition(pb.position, pb.lastUpdate, pb.isPlaying, now);
      const base = { trackId: pb.currentTrack.id, position, serverTime: now, revision: pb.revision };
      this.send(ws, T.SYNC_PLAYBACK, Schemas.PlaybackAction, { ...base, action: Actions.SEEK });
      this.send(ws, T.SYNC_PLAYBACK, Schemas.PlaybackAction, {
        ...base,
        action: pb.isPlaying ? Actions.PLAY : Actions.PAUSE,
      });
    }
    this.send(ws, T.BUFFER_COMPLETE, Schemas.BufferComplete, { trackId: pb.currentTrack.id });
    if (this.barrier?.trackId === p.trackId) this.leaveBarrier(room, info.uid);
  }

  private handleRequestSync(ws: WebSocket, room: RoomData): void {
    const now = this.now();
    const last = this.lastSync.get(ws) ?? 0;
    if (now - last < SYNC_RESPONSE_INTERVAL_MS) return;
    this.lastSync.set(ws, now);
    const pb = room.playback;
    this.send(ws, T.SYNC_STATE, Schemas.SyncState, {
      currentTrack: pb.currentTrack ?? undefined,
      isPlaying: pb.isPlaying,
      position: livePosition(pb.position, pb.lastUpdate, pb.isPlaying, now),
      lastUpdate: now,
      queue: this.queueOf(room),
      volume: pb.volume,
      revision: pb.revision,
    });
  }

  // -------------------------------------------------------------------------
  // Suggestions
  // -------------------------------------------------------------------------

  private handleSuggestTrack(ws: WebSocket, room: RoomData, info: SocketInfo, isHost: boolean, payload: Uint8Array): void {
    const p = decode<{ trackInfo?: TrackInfo }>(Schemas.SuggestTrack, payload);
    if (!p.trackInfo) return this.error(ws, "missing_track_info", "Track info is required");
    const track = sanitizeTrack(p.trackInfo);
    if (!track) return this.error(ws, "invalid_track_info", "Track must have ID and title");
    // The host cannot suggest to themselves; ignore silently.
    if (isHost) return;
    let mine = 0;
    const all = Object.values(room.pending.suggestions);
    for (const s of all) {
      if (s.fromUserId !== info.uid) continue;
      if (s.track.id === track.id) return this.error(ws, "duplicate_suggestion", "You already suggested this track");
      mine++;
    }
    if (all.length >= MAX_PENDING_SUGGESTIONS) return this.error(ws, "suggestions_full", "Too many pending suggestions");
    if (mine >= MAX_SUGGESTIONS_PER_USER) {
      return this.error(ws, "too_many_suggestions", "You have too many pending suggestions");
    }
    const now = this.now();
    const id = `sug_${now}_${randomHex(3)}`;
    const username = room.members[info.uid]!.username;
    room.pending.suggestions[id] = { id, fromUserId: info.uid, fromUsername: username, track, createdAt: now };
    this.save("pending");
    const host = room.meta.hostDisconnectedAt ? null : this.socketOf(room.meta.hostId);
    if (host) {
      this.send(host, T.SUGGESTION_RECEIVED, Schemas.SuggestionReceived, {
        suggestionId: id,
        fromUserId: info.uid,
        fromUsername: username,
        trackInfo: track,
      });
    }
  }

  private handleApproveSuggestion(ws: WebSocket, room: RoomData, payload: Uint8Array): void {
    const p = decode<{ suggestionId: string }>(Schemas.ApproveSuggestion, payload);
    if (!p.suggestionId) return this.error(ws, "missing_suggestion_id", "Suggestion ID is required");
    const suggestion = room.pending.suggestions[p.suggestionId];
    if (!suggestion) return this.error(ws, "suggestion_not_found", "Suggestion not found");
    const queue = this.queueOf(room);
    if (queue.length >= MAX_QUEUE_TRACKS) return this.error(ws, "queue_full", "Queue is full");
    const track: TrackInfo = { ...suggestion.track, suggestedBy: suggestion.fromUsername };
    if (room.playback.currentTrack?.id === track.id || queue.some((t) => t.id === track.id)) {
      return this.error(ws, "duplicate_track", "Track is already playing or queued");
    }
    const next = [track, ...queue];
    if (queueWireSize(next) > MAX_QUEUE_BYTES) return this.error(ws, "queue_too_large", "Queue is too large");

    const now = this.now();
    const dirty = new Set<StorageKey>(["pending"]);
    this.setQueue(room, next, dirty);
    delete room.pending.suggestions[p.suggestionId];
    const revision = this.bumpRevision(room, now);
    this.save(...dirty);
    // Insert-next broadcast, host included, so every player applies it immediately.
    this.broadcast(T.SYNC_PLAYBACK, Schemas.PlaybackAction, {
      action: Actions.QUEUE_ADD,
      trackInfo: track,
      insertNext: true,
      queue: next,
      queueTitle: room.playback.queueTitle,
      serverTime: now,
      revision,
    });
    this.notify(room, suggestion.fromUserId, T.SUGGESTION_APPROVED, Schemas.SuggestionApproved, {
      suggestionId: p.suggestionId,
      trackInfo: track,
    });
  }

  private handleRejectSuggestion(ws: WebSocket, room: RoomData, payload: Uint8Array): void {
    const p = decode<{ suggestionId: string; reason: string }>(Schemas.RejectSuggestion, payload);
    if (!p.suggestionId) return this.error(ws, "missing_suggestion_id", "Suggestion ID is required");
    const suggestion = room.pending.suggestions[p.suggestionId];
    if (!suggestion) return this.error(ws, "suggestion_not_found", "Suggestion not found");
    delete room.pending.suggestions[p.suggestionId];
    this.save("pending");
    this.notify(room, suggestion.fromUserId, T.SUGGESTION_REJECTED, Schemas.SuggestionRejected, {
      suggestionId: p.suggestionId,
      reason: sanitizeString(p.reason, MAX_REASON_LENGTH),
    });
  }
}

function sameTracks(stored: readonly TrackInfo[], offset: number, next: readonly TrackInfo[]): boolean {
  for (let i = 0; i < next.length; i++) {
    const a = stored[offset + i]!;
    const b = next[i]!;
    if (
      a.id !== b.id ||
      a.title !== b.title ||
      a.artist !== b.artist ||
      a.album !== b.album ||
      a.duration !== b.duration ||
      a.thumbnail !== b.thumbnail ||
      a.suggestedBy !== b.suggestedBy
    ) {
      return false;
    }
  }
  return true;
}

/** A copy of the anchor small enough for a WebSocket attachment (limit 2,048 bytes). */
function attachmentPlayback(pb: Playback): Playback {
  const track = pb.currentTrack ? { ...pb.currentTrack } : null;
  let queueTitle = pb.queueTitle;
  const size = () =>
    2 *
    (queueTitle.length +
      (track
        ? track.id.length +
          track.title.length +
          track.artist.length +
          track.album.length +
          track.thumbnail.length +
          track.suggestedBy.length
        : 0));
  if (track && size() > ATTACHMENT_STRING_BUDGET) track.thumbnail = "";
  if (track && size() > ATTACHMENT_STRING_BUDGET) track.album = "";
  if (size() > ATTACHMENT_STRING_BUDGET) {
    queueTitle = sanitizeString(queueTitle, 40);
    if (track) {
      track.title = sanitizeString(track.title, 80);
      track.artist = sanitizeString(track.artist, 80);
    }
  }
  return { ...pb, currentTrack: track, queueTitle };
}
