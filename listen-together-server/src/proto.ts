// Neuma Listen Together server.
// Port of MetrolistGroup/metroserver (https://github.com/MetrolistGroup/metroserver),
// licensed under GPL-3.0. See LICENSE in this directory.
//
// A small schema-driven protobuf (proto3) encoder/decoder for the messages in
// app/src/main/proto/listentogether.proto. Hand-written instead of a generated
// library to keep the bundle and per-message CPU small.

type Scalar = "string" | "bytes" | "bool" | "int64" | "uint64" | "float";
type FieldType = Scalar | Schema;

interface FieldDef {
  /** Field number. */
  readonly n: number;
  /** Property name on the JS object. */
  readonly k: string;
  readonly t: FieldType;
  /** Repeated field. */
  readonly r?: boolean;
}

export type Schema = readonly FieldDef[];

const textEncoder = new TextEncoder();
const textDecoder = new TextDecoder("utf-8", { fatal: false, ignoreBOM: true });

export class ProtoError extends Error {}

class Writer {
  private buf: Uint8Array;
  private pos = 0;

  constructor(initial = 64) {
    this.buf = new Uint8Array(initial);
  }

  private ensure(extra: number): void {
    if (this.pos + extra <= this.buf.length) return;
    let size = this.buf.length * 2;
    while (size < this.pos + extra) size *= 2;
    const next = new Uint8Array(size);
    next.set(this.buf.subarray(0, this.pos));
    this.buf = next;
  }

  byte(b: number): void {
    this.ensure(1);
    this.buf[this.pos++] = b;
  }

  /** Writes a non-negative integer up to 2^53 as a varint. */
  varint(value: number): void {
    this.ensure(10);
    while (value >= 0x80) {
      this.buf[this.pos++] = (value % 0x80) | 0x80;
      value = Math.floor(value / 0x80);
    }
    this.buf[this.pos++] = value;
  }

  /** Writes a signed int64 (negative values use 10-byte two's complement). */
  int64(value: number): void {
    if (value >= 0) {
      this.varint(value);
      return;
    }
    let big = BigInt.asUintN(64, BigInt(Math.trunc(value)));
    this.ensure(10);
    while (big >= 0x80n) {
      this.buf[this.pos++] = Number(big & 0x7fn) | 0x80;
      big >>= 7n;
    }
    this.buf[this.pos++] = Number(big);
  }

  tag(field: number, wire: number): void {
    this.varint(field * 8 + wire);
  }

  bytes(data: Uint8Array): void {
    this.varint(data.length);
    this.ensure(data.length);
    this.buf.set(data, this.pos);
    this.pos += data.length;
  }

  string(value: string): void {
    // UTF-8 needs at most 3 bytes per UTF-16 code unit.
    const max = value.length * 3;
    if (max < 128) {
      this.ensure(1 + max);
      const start = this.pos + 1;
      const { written } = textEncoder.encodeInto(value, this.buf.subarray(start, start + max));
      this.buf[this.pos] = written;
      this.pos = start + written;
      return;
    }
    this.bytes(textEncoder.encode(value));
  }

  float(value: number): void {
    this.ensure(4);
    new DataView(this.buf.buffer, this.buf.byteOffset + this.pos, 4).setFloat32(0, value, true);
    this.pos += 4;
  }

  finish(): Uint8Array {
    return this.buf.subarray(0, this.pos);
  }
}

function isDefault(t: FieldType, value: unknown): boolean {
  if (value === undefined || value === null) return true;
  switch (t) {
    case "string":
      return value === "";
    case "bytes":
      return (value as Uint8Array).length === 0;
    case "bool":
      return value === false;
    case "int64":
    case "uint64":
    case "float":
      return value === 0;
    default:
      return false;
  }
}

function writeValue(w: Writer, f: FieldDef, value: unknown): void {
  switch (f.t) {
    case "string":
      w.tag(f.n, 2);
      w.string(value as string);
      return;
    case "bytes":
      w.tag(f.n, 2);
      w.bytes(value as Uint8Array);
      return;
    case "bool":
      w.tag(f.n, 0);
      w.byte(value ? 1 : 0);
      return;
    case "int64":
      w.tag(f.n, 0);
      w.int64(value as number);
      return;
    case "uint64":
      w.tag(f.n, 0);
      w.varint(Math.max(0, Math.trunc(value as number)));
      return;
    case "float":
      w.tag(f.n, 5);
      w.float(value as number);
      return;
    default:
      w.tag(f.n, 2);
      w.bytes(encode(f.t, value as Record<string, unknown>));
  }
}

/** Encodes `obj` with `schema`; proto3 default values are omitted. */
export function encode(schema: Schema, obj: object): Uint8Array {
  const w = new Writer();
  const record = obj as Record<string, unknown>;
  for (const f of schema) {
    const value = record[f.k];
    if (f.r) {
      if (!Array.isArray(value)) continue;
      for (const item of value) writeValue(w, f, item);
    } else if (!isDefault(f.t, value)) {
      writeValue(w, f, value);
    }
  }
  return w.finish();
}

class Reader {
  pos = 0;
  constructor(readonly buf: Uint8Array) {}

  get done(): boolean {
    return this.pos >= this.buf.length;
  }

  /** Reads a varint as an unsigned BigInt-free number when it fits in 49 bits. */
  private rawVarint(): { small: number; bytes: number[] | null } {
    let result = 0;
    let multiplier = 1;
    for (let i = 0; i < 10; i++) {
      if (this.pos >= this.buf.length) throw new ProtoError("truncated varint");
      const b = this.buf[this.pos++]!;
      if (i < 7) {
        result += (b & 0x7f) * multiplier;
        multiplier *= 0x80;
        if (b < 0x80) return { small: result, bytes: null };
      } else {
        // Rare long varint (negative int64 or huge value): redo with BigInt.
        this.pos -= i + 1;
        return { small: 0, bytes: this.collectBytes() };
      }
    }
    throw new ProtoError("varint too long");
  }

  private collectBytes(): number[] {
    const out: number[] = [];
    for (let i = 0; i < 10; i++) {
      if (this.pos >= this.buf.length) throw new ProtoError("truncated varint");
      const b = this.buf[this.pos++]!;
      out.push(b);
      if (b < 0x80) return out;
    }
    throw new ProtoError("varint too long");
  }

  private big(bytes: number[]): bigint {
    let v = 0n;
    for (let i = bytes.length - 1; i >= 0; i--) v = (v << 7n) | BigInt(bytes[i]! & 0x7f);
    return v;
  }

  uint(): number {
    const { small, bytes } = this.rawVarint();
    return bytes ? Number(BigInt.asUintN(64, this.big(bytes))) : small;
  }

  int(): number {
    const { small, bytes } = this.rawVarint();
    return bytes ? Number(BigInt.asIntN(64, this.big(bytes))) : small;
  }

  lengthDelimited(): Uint8Array {
    const len = this.uint();
    if (this.pos + len > this.buf.length) throw new ProtoError("truncated field");
    const out = this.buf.subarray(this.pos, this.pos + len);
    this.pos += len;
    return out;
  }

  float(): number {
    if (this.pos + 4 > this.buf.length) throw new ProtoError("truncated float");
    const v = new DataView(this.buf.buffer, this.buf.byteOffset + this.pos, 4).getFloat32(0, true);
    this.pos += 4;
    return v;
  }

  skip(wire: number): void {
    switch (wire) {
      case 0:
        this.uint();
        return;
      case 1:
        this.pos += 8;
        break;
      case 2:
        this.lengthDelimited();
        return;
      case 5:
        this.pos += 4;
        break;
      default:
        throw new ProtoError(`unsupported wire type ${wire}`);
    }
    if (this.pos > this.buf.length) throw new ProtoError("truncated field");
  }
}

function defaultFor(t: FieldType): unknown {
  switch (t) {
    case "string":
      return "";
    case "bytes":
      return new Uint8Array(0);
    case "bool":
      return false;
    case "int64":
    case "uint64":
    case "float":
      return 0;
    default:
      return undefined;
  }
}

const schemaIndex = new WeakMap<Schema, Map<number, FieldDef>>();

function indexOf(schema: Schema): Map<number, FieldDef> {
  let index = schemaIndex.get(schema);
  if (!index) {
    index = new Map(schema.map((f) => [f.n, f]));
    schemaIndex.set(schema, index);
  }
  return index;
}

const expectedWire: Record<Scalar, number> = {
  string: 2,
  bytes: 2,
  bool: 0,
  int64: 0,
  uint64: 0,
  float: 5,
};

/** Decodes `buf` with `schema`. Missing fields get proto3 defaults; nested messages are undefined. */
export function decode<T>(schema: Schema, buf: Uint8Array): T {
  const out: Record<string, unknown> = {};
  for (const f of schema) out[f.k] = f.r ? [] : defaultFor(f.t);
  const index = indexOf(schema);
  const r = new Reader(buf);
  while (!r.done) {
    const key = r.uint();
    const field = Math.floor(key / 8);
    const wire = key % 8;
    const f = index.get(field);
    const want = f ? (typeof f.t === "string" ? expectedWire[f.t] : 2) : -1;
    if (!f || want !== wire) {
      r.skip(wire);
      continue;
    }
    let value: unknown;
    switch (f.t) {
      case "string":
        value = textDecoder.decode(r.lengthDelimited());
        break;
      case "bytes":
        value = r.lengthDelimited();
        break;
      case "bool":
        value = r.uint() !== 0;
        break;
      case "int64":
        value = r.int();
        break;
      case "uint64":
        value = r.uint();
        break;
      case "float":
        value = r.float();
        break;
      default:
        value = decode(f.t, r.lengthDelimited());
    }
    if (f.r) (out[f.k] as unknown[]).push(value);
    else out[f.k] = value;
  }
  return out as T;
}

// ---------------------------------------------------------------------------
// Schemas — field numbers mirror app/src/main/proto/listentogether.proto.
// ---------------------------------------------------------------------------

export interface TrackInfo {
  id: string;
  title: string;
  artist: string;
  album: string;
  duration: number;
  thumbnail: string;
  suggestedBy: string;
}

export interface UserInfo {
  userId: string;
  username: string;
  isHost: boolean;
  isConnected: boolean;
}

export interface RoomState {
  roomCode: string;
  hostId: string;
  users: UserInfo[];
  currentTrack?: TrackInfo | undefined;
  isPlaying: boolean;
  position: number;
  lastUpdate: number;
  volume: number;
  queue: TrackInfo[];
  revision: number;
}

export interface PlaybackActionPayload {
  action: string;
  trackId: string;
  position: number;
  trackInfo?: TrackInfo | undefined;
  insertNext: boolean;
  queue: TrackInfo[];
  queueTitle: string;
  volume: number;
  serverTime: number;
  revision: number;
  capturedAtServerTime: number;
}

export interface SyncStatePayload {
  currentTrack?: TrackInfo | undefined;
  isPlaying: boolean;
  position: number;
  lastUpdate: number;
  queue: TrackInfo[];
  volume: number;
  revision: number;
}

export interface Envelope {
  type: string;
  payload: Uint8Array;
  compressed: boolean;
}

const TrackInfoS: Schema = [
  { n: 1, k: "id", t: "string" },
  { n: 2, k: "title", t: "string" },
  { n: 3, k: "artist", t: "string" },
  { n: 4, k: "album", t: "string" },
  { n: 5, k: "duration", t: "int64" },
  { n: 6, k: "thumbnail", t: "string" },
  { n: 7, k: "suggestedBy", t: "string" },
];

const UserInfoS: Schema = [
  { n: 1, k: "userId", t: "string" },
  { n: 2, k: "username", t: "string" },
  { n: 3, k: "isHost", t: "bool" },
  { n: 4, k: "isConnected", t: "bool" },
];

const RoomStateS: Schema = [
  { n: 1, k: "roomCode", t: "string" },
  { n: 2, k: "hostId", t: "string" },
  { n: 3, k: "users", t: UserInfoS, r: true },
  { n: 4, k: "currentTrack", t: TrackInfoS },
  { n: 5, k: "isPlaying", t: "bool" },
  { n: 6, k: "position", t: "int64" },
  { n: 7, k: "lastUpdate", t: "int64" },
  { n: 8, k: "volume", t: "float" },
  { n: 9, k: "queue", t: TrackInfoS, r: true },
  { n: 10, k: "revision", t: "uint64" },
];

const userAndName: Schema = [
  { n: 1, k: "userId", t: "string" },
  { n: 2, k: "username", t: "string" },
];

export const Schemas = {
  Envelope: [
    { n: 1, k: "type", t: "string" },
    { n: 2, k: "payload", t: "bytes" },
    { n: 3, k: "compressed", t: "bool" },
  ],
  TrackInfo: TrackInfoS,
  UserInfo: UserInfoS,
  RoomState: RoomStateS,
  // Client -> Server
  CreateRoom: [{ n: 1, k: "username", t: "string" }],
  JoinRoom: [
    { n: 1, k: "roomCode", t: "string" },
    { n: 2, k: "username", t: "string" },
  ],
  ApproveJoin: [{ n: 1, k: "userId", t: "string" }],
  RejectJoin: [
    { n: 1, k: "userId", t: "string" },
    { n: 2, k: "reason", t: "string" },
  ],
  PlaybackAction: [
    { n: 1, k: "action", t: "string" },
    { n: 2, k: "trackId", t: "string" },
    { n: 3, k: "position", t: "int64" },
    { n: 4, k: "trackInfo", t: TrackInfoS },
    { n: 5, k: "insertNext", t: "bool" },
    { n: 6, k: "queue", t: TrackInfoS, r: true },
    { n: 7, k: "queueTitle", t: "string" },
    { n: 8, k: "volume", t: "float" },
    { n: 9, k: "serverTime", t: "int64" },
    { n: 10, k: "revision", t: "uint64" },
    { n: 11, k: "capturedAtServerTime", t: "int64" },
  ],
  Ping: [
    { n: 1, k: "clientTime", t: "int64" },
    { n: 2, k: "sequence", t: "uint64" },
  ],
  BufferReady: [{ n: 1, k: "trackId", t: "string" }],
  KickUser: [
    { n: 1, k: "userId", t: "string" },
    { n: 2, k: "reason", t: "string" },
  ],
  TransferHost: [{ n: 1, k: "newHostId", t: "string" }],
  SuggestTrack: [{ n: 1, k: "trackInfo", t: TrackInfoS }],
  ApproveSuggestion: [{ n: 1, k: "suggestionId", t: "string" }],
  RejectSuggestion: [
    { n: 1, k: "suggestionId", t: "string" },
    { n: 2, k: "reason", t: "string" },
  ],
  Reconnect: [{ n: 1, k: "sessionToken", t: "string" }],
  ClientCapabilities: [
    { n: 1, k: "supportsProtobuf", t: "bool" },
    { n: 2, k: "supportsCompression", t: "bool" },
    { n: 3, k: "clientVersion", t: "string" },
  ],
  // Server -> Client
  RoomCreated: [
    { n: 1, k: "roomCode", t: "string" },
    { n: 2, k: "userId", t: "string" },
    { n: 3, k: "sessionToken", t: "string" },
  ],
  JoinRequest: userAndName,
  JoinApproved: [
    { n: 1, k: "roomCode", t: "string" },
    { n: 2, k: "userId", t: "string" },
    { n: 3, k: "sessionToken", t: "string" },
    { n: 4, k: "state", t: RoomStateS },
  ],
  JoinRejected: [{ n: 1, k: "reason", t: "string" }],
  UserJoined: userAndName,
  UserLeft: userAndName,
  BufferWait: [
    { n: 1, k: "trackId", t: "string" },
    { n: 2, k: "waitingFor", t: "string", r: true },
  ],
  BufferComplete: [{ n: 1, k: "trackId", t: "string" }],
  Error: [
    { n: 1, k: "code", t: "string" },
    { n: 2, k: "message", t: "string" },
  ],
  HostChanged: [
    { n: 1, k: "newHostId", t: "string" },
    { n: 2, k: "newHostName", t: "string" },
  ],
  Kicked: [{ n: 1, k: "reason", t: "string" }],
  SyncState: [
    { n: 1, k: "currentTrack", t: TrackInfoS },
    { n: 2, k: "isPlaying", t: "bool" },
    { n: 3, k: "position", t: "int64" },
    { n: 4, k: "lastUpdate", t: "int64" },
    { n: 5, k: "queue", t: TrackInfoS, r: true },
    { n: 6, k: "volume", t: "float" },
    { n: 7, k: "revision", t: "uint64" },
  ],
  Pong: [
    { n: 1, k: "clientTime", t: "int64" },
    { n: 2, k: "serverReceiveTime", t: "int64" },
    { n: 3, k: "serverSendTime", t: "int64" },
    { n: 4, k: "sequence", t: "uint64" },
  ],
  Reconnected: [
    { n: 1, k: "roomCode", t: "string" },
    { n: 2, k: "userId", t: "string" },
    { n: 3, k: "state", t: RoomStateS },
    { n: 4, k: "isHost", t: "bool" },
  ],
  UserReconnected: userAndName,
  UserDisconnected: userAndName,
  SuggestionReceived: [
    { n: 1, k: "suggestionId", t: "string" },
    { n: 2, k: "fromUserId", t: "string" },
    { n: 3, k: "fromUsername", t: "string" },
    { n: 4, k: "trackInfo", t: TrackInfoS },
  ],
  SuggestionApproved: [
    { n: 1, k: "suggestionId", t: "string" },
    { n: 2, k: "trackInfo", t: TrackInfoS },
  ],
  SuggestionRejected: [
    { n: 1, k: "suggestionId", t: "string" },
    { n: 2, k: "reason", t: "string" },
  ],
  ServerCapabilities: [
    { n: 1, k: "supportsProtobuf", t: "bool" },
    { n: 2, k: "supportsCompression", t: "bool" },
    { n: 3, k: "serverVersion", t: "string" },
  ],
} satisfies Record<string, Schema>;
