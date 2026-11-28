// Neuma Listen Together server tests.
// Port of MetrolistGroup/metroserver (https://github.com/MetrolistGroup/metroserver),
// licensed under GPL-3.0. See LICENSE in this directory.

import { env, runInDurableObject, SELF } from "cloudflare:test";
import { MessageTypes as T } from "../src/constants";
import { decode, encode, Schemas, type Envelope, type Schema, type TrackInfo } from "../src/proto";

const serverSchemas: Record<string, Schema> = {
  [T.ROOM_CREATED]: Schemas.RoomCreated,
  [T.JOIN_REQUEST]: Schemas.JoinRequest,
  [T.JOIN_APPROVED]: Schemas.JoinApproved,
  [T.JOIN_REJECTED]: Schemas.JoinRejected,
  [T.USER_JOINED]: Schemas.UserJoined,
  [T.USER_LEFT]: Schemas.UserLeft,
  [T.SYNC_PLAYBACK]: Schemas.PlaybackAction,
  [T.BUFFER_WAIT]: Schemas.BufferWait,
  [T.BUFFER_COMPLETE]: Schemas.BufferComplete,
  [T.ERROR]: Schemas.Error,
  [T.PONG]: Schemas.Pong,
  [T.HOST_CHANGED]: Schemas.HostChanged,
  [T.KICKED]: Schemas.Kicked,
  [T.SYNC_STATE]: Schemas.SyncState,
  [T.RECONNECTED]: Schemas.Reconnected,
  [T.USER_RECONNECTED]: Schemas.UserReconnected,
  [T.USER_DISCONNECTED]: Schemas.UserDisconnected,
  [T.SUGGESTION_RECEIVED]: Schemas.SuggestionReceived,
  [T.SUGGESTION_APPROVED]: Schemas.SuggestionApproved,
  [T.SUGGESTION_REJECTED]: Schemas.SuggestionRejected,
  [T.SERVER_CAPABILITIES]: Schemas.ServerCapabilities,
};

// eslint-disable-next-line @typescript-eslint/no-explicit-any
type Payload = any;

interface Received {
  type: string;
  payload: Payload;
}

export async function gzip(data: Uint8Array): Promise<Uint8Array> {
  const stream = new Blob([data]).stream().pipeThrough(new CompressionStream("gzip"));
  return new Uint8Array(await new Response(stream).arrayBuffer());
}

let ipCounter = 0;
/** A fresh documentation-range IP per call so room-creation limits don't leak between tests. */
export function freshIp(): string {
  ipCounter++;
  return `198.51.${Math.floor(ipCounter / 250)}.${(ipCounter % 250) + 1}`;
}

export class TestClient {
  readonly inbox: Received[] = [];
  closeCode: number | null = null;
  private listeners: (() => void)[] = [];

  private constructor(readonly ws: WebSocket) {
    // Test-side sockets deliver Blobs; a promise chain keeps arrival order while converting.
    let chain = Promise.resolve();
    ws.addEventListener("message", (event) => {
      const data = event.data as ArrayBuffer | Blob;
      chain = chain.then(async () => {
        const bytes = new Uint8Array(data instanceof Blob ? await data.arrayBuffer() : data);
        const env = decode<Envelope>(Schemas.Envelope, bytes);
        const schema = serverSchemas[env.type];
        this.inbox.push({ type: env.type, payload: schema ? decode(schema, env.payload) : env.payload });
        this.wake();
      });
    });
    ws.addEventListener("close", (event) => {
      chain = chain.then(() => {
        this.closeCode = event.code;
        this.wake();
      });
    });
  }

  private wake(): void {
    const listeners = this.listeners;
    this.listeners = [];
    for (const l of listeners) l();
  }

  static async open(path: string, ip = freshIp()): Promise<TestClient> {
    const response = await SELF.fetch(`https://neuma-rooms.test${path}`, {
      headers: { Upgrade: "websocket", "CF-Connecting-IP": ip },
    });
    const ws = response.webSocket;
    if (!ws) throw new Error(`no websocket (status ${response.status})`);
    ws.accept();
    return new TestClient(ws);
  }

  async send(type: string, schema: Schema | null, payload: object | null, compress = false): Promise<void> {
    let bytes = schema && payload ? encode(schema, payload) : new Uint8Array(0);
    if (compress) bytes = await gzip(bytes);
    this.ws.send(encode(Schemas.Envelope, { type, payload: bytes, compressed: compress }));
  }

  /** Waits for (and removes) the first message of `type`. */
  async next(type: string, timeoutMs = 3000): Promise<Payload> {
    const deadline = Date.now() + timeoutMs;
    for (;;) {
      const index = this.inbox.findIndex((m) => m.type === type);
      if (index >= 0) return this.inbox.splice(index, 1)[0]!.payload;
      const remaining = deadline - Date.now();
      if (remaining <= 0) {
        throw new Error(`timed out waiting for ${type}; inbox: ${this.inbox.map((m) => m.type).join(", ") || "(empty)"}`);
      }
      await new Promise<void>((resolve) => {
        const timer = setTimeout(resolve, remaining);
        this.listeners.push(() => {
          clearTimeout(timer);
          resolve();
        });
      });
    }
  }

  async nextError(code: string): Promise<Payload> {
    for (;;) {
      const error = await this.next(T.ERROR);
      if (error.code === code) return error;
    }
  }

  async waitClosed(timeoutMs = 3000): Promise<number> {
    const deadline = Date.now() + timeoutMs;
    while (this.closeCode === null) {
      if (Date.now() > deadline) throw new Error("socket did not close");
      await new Promise((r) => setTimeout(r, 10));
    }
    return this.closeCode;
  }

  /** Lets in-flight messages arrive, then reports whether any of `type` came in. */
  async received(type: string, settleMs = 150): Promise<boolean> {
    await new Promise((r) => setTimeout(r, settleMs));
    return this.inbox.some((m) => m.type === type);
  }

  close(): void {
    try {
      this.ws.close(1000, "bye");
    } catch {
      // ignore
    }
  }
}

export function track(id: string, title = `Song ${id}`): TrackInfo {
  return { id, title, artist: "Artist", album: "Album", duration: 180_000, thumbnail: "", suggestedBy: "" };
}

export interface Host {
  client: TestClient;
  code: string;
  userId: string;
  sessionToken: string;
}

export async function createRoom(username = "Host", ip = freshIp()): Promise<Host> {
  const client = await TestClient.open("/ws?create=1", ip);
  await client.send(T.CREATE_ROOM, Schemas.CreateRoom, { username });
  const created = await client.next(T.ROOM_CREATED);
  return { client, code: created.roomCode, userId: created.userId, sessionToken: created.sessionToken };
}

export interface Guest {
  client: TestClient;
  userId: string;
  sessionToken: string;
  state: Payload;
}

/** Joins `host`'s room and gets approved by the host. */
export async function joinRoom(host: Host, username: string): Promise<Guest> {
  const client = await TestClient.open(`/ws?room=${host.code}`);
  await client.send(T.JOIN_ROOM, Schemas.JoinRoom, { roomCode: host.code, username });
  const request = await host.client.next(T.JOIN_REQUEST);
  await host.client.send(T.APPROVE_JOIN, Schemas.ApproveJoin, { userId: request.userId });
  const approved = await client.next(T.JOIN_APPROVED);
  await host.client.next(T.USER_JOINED);
  return { client, userId: approved.userId, sessionToken: approved.sessionToken, state: approved.state };
}

export function roomStub(code: string) {
  return env.ROOMS.get(env.ROOMS.idFromName(code));
}

/** Moves the room object's clock forward (its alarms compare against this clock). */
export async function advanceRoomClock(code: string, ms: number): Promise<void> {
  await runInDurableObject(roomStub(code), (instance) => {
    (instance as unknown as { clockSkewMs: number }).clockSkewMs += ms;
  });
}
