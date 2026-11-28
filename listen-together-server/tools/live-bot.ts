// Live test client for the Neuma Listen Together server.
// Port of MetrolistGroup/metroserver (https://github.com/MetrolistGroup/metroserver),
// licensed under GPL-3.0. See LICENSE in this directory.
//
// Usage (Node 22+, from listen-together-server/):
//   npx tsx tools/live-bot.ts server                 end-to-end checks with bots only
//   npx tsx tools/live-bot.ts host [seconds]         create a room and run a scripted session
//   npx tsx tools/live-bot.ts guest CODE [seconds]   join a room (e.g. one the app created)
// Set NEUMA_ROOMS_HOST to target another deployment.

import { decodeEnvelope, encodeEnvelope } from "../src/codec";
import { Actions as A, MessageTypes as T } from "../src/constants";
import { decode, Schemas, type Schema, type TrackInfo } from "../src/proto";

const HOST = process.env.NEUMA_ROOMS_HOST ?? "neuma-rooms.neuma.workers.dev";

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
};

// eslint-disable-next-line @typescript-eslint/no-explicit-any
type Msg = { type: string; payload: any; at: number };

const t0 = Date.now();
const stamp = () => `+${((Date.now() - t0) / 1000).toFixed(1)}s`;

class Bot {
  readonly inbox: Msg[] = [];
  closed: { code: number; reason: string } | null = null;
  private waiters: (() => void)[] = [];

  private constructor(readonly name: string, readonly ws: WebSocket, readonly quiet: boolean) {
    ws.binaryType = "arraybuffer";
    ws.addEventListener("message", async (e) => {
      const { type, payload } = await decodeEnvelope(new Uint8Array(e.data as ArrayBuffer));
      const schema = serverSchemas[type];
      const msg = { type, payload: schema ? decode(schema, payload) : {}, at: Date.now() };
      this.inbox.push(msg);
      if (!quiet && type !== T.PONG) console.log(`${stamp()} [${name}] <- ${type} ${brief(msg.payload)}`);
      this.waiters.splice(0).forEach((w) => w());
    });
    ws.addEventListener("close", (e) => {
      this.closed = { code: e.code, reason: e.reason };
      if (!quiet) console.log(`${stamp()} [${name}] closed ${e.code} ${e.reason}`);
      this.waiters.splice(0).forEach((w) => w());
    });
  }

  static open(name: string, query: string, quiet = false): Promise<Bot> {
    const ws = new WebSocket(`wss://${HOST}/ws?${query}`);
    return new Promise((resolve, reject) => {
      ws.addEventListener("open", () => resolve(new Bot(name, ws, quiet)), { once: true });
      ws.addEventListener("error", () => reject(new Error(`${name}: connection failed`)), { once: true });
    });
  }

  send(type: string, schema: Schema | null, payload: object | null) {
    if (!this.quiet) console.log(`${stamp()} [${this.name}] -> ${type} ${payload ? brief(payload) : ""}`);
    this.ws.send(encodeEnvelope(type, schema, payload));
  }

  /** Waits for the next message of [type] that arrived after [since] (default: any time). */
  async next(type: string, timeoutMs = 10_000, since = 0): Promise<Msg> {
    const deadline = Date.now() + timeoutMs;
    for (;;) {
      const hit = this.inbox.find((m) => m.type === type && m.at >= since);
      if (hit) {
        this.inbox.splice(this.inbox.indexOf(hit), 1);
        return hit;
      }
      if (this.closed && type !== "close") throw new Error(`${this.name}: closed while waiting for ${type}`);
      const left = deadline - Date.now();
      if (left <= 0) throw new Error(`${this.name}: timed out waiting for ${type}`);
      await new Promise<void>((r) => {
        const timer = setTimeout(r, left);
        this.waiters.push(() => {
          clearTimeout(timer);
          r();
        });
      });
    }
  }

  async waitClosed(timeoutMs = 10_000) {
    const deadline = Date.now() + timeoutMs;
    while (!this.closed && Date.now() < deadline) await new Promise((r) => setTimeout(r, 100));
    if (!this.closed) throw new Error(`${this.name}: not closed`);
    return this.closed;
  }

  close() {
    try {
      this.ws.close(1000, "bye");
    } catch {
      /* already closed */
    }
  }
}

function brief(p: object): string {
  const s = JSON.stringify(p, (k, v) => (k === "sessionToken" ? "<token>" : typeof v === "bigint" ? Number(v) : v));
  return s.length > 220 ? `${s.slice(0, 220)}…` : s;
}

const sleep = (ms: number) => new Promise((r) => setTimeout(r, ms));

const track = (id: string, title: string, artist: string, durationMs: number): TrackInfo => ({
  id,
  title,
  artist,
  album: "",
  duration: durationMs,
  thumbnail: `https://i.ytimg.com/vi/${id}/hqdefault.jpg`,
  suggestedBy: "",
});
const SUGAR = track("09R8_2nJtjg", "Sugar", "Maroon 5", 301_000);
const MAPS = track("NmugSMBh_iI", "Maps", "Maroon 5", 196_000);

function play(action: string, t: TrackInfo, positionMs: number) {
  return { action, trackId: t.id, position: positionMs, trackInfo: t, insertNext: false, queue: [], queueTitle: "", volume: 1, serverTime: 0, revision: 0, capturedAtServerTime: 0 };
}

let failures = 0;
function check(label: string, ok: boolean, detail = "") {
  console.log(`${ok ? "PASS" : "FAIL"}  ${label}${detail ? `  (${detail})` : ""}`);
  if (!ok) failures++;
}

async function serverScenario() {
  // Create + join with approval.
  const host = await Bot.open("host", "create=1", true);
  host.send(T.CREATE_ROOM, Schemas.CreateRoom, { username: "Host Bot" });
  const created = (await host.next(T.ROOM_CREATED)).payload;
  check("create room returns a 6-char code", /^[A-HJKMNP-Z2-9]{6}$/.test(created.roomCode), created.roomCode);
  const code = created.roomCode as string;

  const guest = await Bot.open("guest", `room=${code}`, true);
  guest.send(T.JOIN_ROOM, Schemas.JoinRoom, { roomCode: code, username: "Guest Bot" });
  const req = (await host.next(T.JOIN_REQUEST)).payload;
  check("host receives join request", req.username === "Guest Bot");
  host.send(T.APPROVE_JOIN, Schemas.ApproveJoin, { userId: req.userId });
  const approved = (await guest.next(T.JOIN_APPROVED)).payload;
  check("guest approved with room state", approved.state?.users?.length === 2, `${approved.state?.users?.length} users`);
  const guestToken = approved.sessionToken as string;

  // Playback anchor stamped by the server.
  const before = Date.now();
  host.send(T.PLAYBACK_ACTION, Schemas.PlaybackAction, play(A.CHANGE_TRACK, SUGAR, 0));
  const sync = (await guest.next(T.SYNC_PLAYBACK, 10_000, before)).payload;
  check("guest receives track change with track info", sync.trackInfo?.title === "Sugar");
  check("server stamps server_time and revision", Number(sync.serverTime) > 0 && Number(sync.revision) > 0, `rev ${Number(sync.revision)}`);
  guest.send(T.BUFFER_READY, Schemas.BufferReady, { trackId: SUGAR.id });
  host.send(T.PLAYBACK_ACTION, Schemas.PlaybackAction, play(A.PLAY, SUGAR, 1_000));
  // BUFFER_READY is answered with seek + play/pause for the guest itself, so the
  // host's PLAY may arrive after those; skip them instead of taking the first one.
  const seen: string[] = [];
  let playMsg: Msg["payload"] | null = null;
  while (seen.length < 5) {
    const msg = (await guest.next(T.SYNC_PLAYBACK, 10_000, before)).payload;
    seen.push(msg.action);
    if (msg.action === A.PLAY && Number(msg.position) >= 1_000) {
      playMsg = msg;
      break;
    }
  }
  check("guest receives play anchor", playMsg !== null, seen.join(" -> "));

  // Guests cannot control playback.
  guest.send(T.PLAYBACK_ACTION, Schemas.PlaybackAction, play(A.PAUSE, SUGAR, 2_000));
  const err = (await guest.next(T.ERROR)).payload;
  check("guest playback action rejected", err.code === "not_host", err.code);

  // Clock sync.
  guest.send(T.PING, Schemas.Ping, { clientTime: Date.now(), sequence: 1 });
  const pong = (await guest.next(T.PONG)).payload;
  check("ping returns server receive/send times", Number(pong.serverReceiveTime) > 0 && Number(pong.serverSendTime) >= Number(pong.serverReceiveTime), `clock skew ${Number(pong.serverReceiveTime) - Date.now()} ms`);

  // Late sync request returns the anchor.
  guest.send(T.REQUEST_SYNC, null, null);
  const state = (await guest.next(T.SYNC_STATE)).payload;
  check("sync state carries current track and play state", state.currentTrack?.id === SUGAR.id && state.isPlaying === true);

  // Suggestion approve inserts into the queue.
  guest.send(T.SUGGEST_TRACK, Schemas.SuggestTrack, { trackInfo: MAPS });
  const sug = (await host.next(T.SUGGESTION_RECEIVED)).payload;
  check("host receives suggestion", sug.trackInfo?.id === MAPS.id);
  host.send(T.APPROVE_SUGGESTION, Schemas.ApproveSuggestion, { suggestionId: sug.suggestionId });
  await guest.next(T.SUGGESTION_APPROVED);
  check("guest told its suggestion was approved", true);

  // Reconnect with the session token after a dropped socket.
  guest.close();
  await host.next(T.USER_DISCONNECTED, 15_000);
  check("host sees guest disconnect", true);
  const guest2 = await Bot.open("guest2", `room=${code}`, true);
  guest2.send(T.RECONNECT, Schemas.Reconnect, { sessionToken: guestToken });
  const rec = (await guest2.next(T.RECONNECTED)).payload;
  check("guest reconnects with its session", rec.state?.currentTrack?.id === SUGAR.id);
  await host.next(T.USER_RECONNECTED);

  // Host transfer and kick.
  host.send(T.TRANSFER_HOST, Schemas.TransferHost, { newHostId: req.userId });
  const hc = (await guest2.next(T.HOST_CHANGED)).payload;
  check("host transfer reaches guest", hc.newHostId === req.userId);
  guest2.send(T.KICK_USER, Schemas.KickUser, { userId: created.userId, reason: "test kick" });
  const kicked = (await host.next(T.KICKED)).payload;
  check("kicked user gets reason", kicked.reason === "test kick", kicked.reason);
  const closed = await host.waitClosed();
  check("kicked socket is closed", closed.code > 0, String(closed.code));

  // Unknown room.
  const lost = await Bot.open("lost", "room=ZZZZZZ", true);
  const nf = (await lost.next(T.ERROR)).payload;
  check("unknown room returns room_not_found", nf.code === "room_not_found", nf.code);
  guest2.send(T.LEAVE_ROOM, null, null);
  guest2.close();
  lost.close();
  console.log(failures === 0 ? "\nALL SERVER CHECKS PASSED" : `\n${failures} CHECK(S) FAILED`);
  process.exitCode = failures === 0 ? 0 : 1;
}

/** Creates a room, approves everyone, and runs a timed playback script for an app guest. */
async function hostScenario(seconds: number) {
  const host = await Bot.open("host", "create=1", true);
  host.send(T.CREATE_ROOM, Schemas.CreateRoom, { username: "Host Bot" });
  const created = (await host.next(T.ROOM_CREATED)).payload;
  console.log(`ROOM_CODE=${created.roomCode}`);
  // ANCHOR lines let a tester compute where the host "is": position + (now - epoch) while playing.
  const act = (action: string, t: TrackInfo, positionMs: number, playing: boolean) => {
    console.log(`ANCHOR ${Date.now()} ${action} ${t.id} ${positionMs} ${playing ? 1 : 0}`);
    host.send(T.PLAYBACK_ACTION, Schemas.PlaybackAction, play(action, t, positionMs));
  };
  let startedAt = Date.now();
  act(A.CHANGE_TRACK, SUGAR, 0, true);
  act(A.PLAY, SUGAR, 0, true);
  const pos = () => Date.now() - startedAt;
  const end = Date.now() + seconds * 1000;
  let script = [
    { at: 45, run: () => act(A.PAUSE, SUGAR, pos(), false) },
    { at: 60, run: () => act(A.SEEK, SUGAR, 120_000, false) },
    { at: 62, run: () => { startedAt = Date.now() - 120_000; act(A.PLAY, SUGAR, 120_000, true); } },
    { at: 90, run: () => { startedAt = Date.now(); act(A.CHANGE_TRACK, MAPS, 0, true); act(A.PLAY, MAPS, 0, true); } },
  ];
  let joinedAt = 0;
  while (Date.now() < end && !host.closed) {
    const req = host.inbox.find((m) => m.type === T.JOIN_REQUEST);
    if (req) {
      host.inbox.splice(host.inbox.indexOf(req), 1);
      host.send(T.APPROVE_JOIN, Schemas.ApproveJoin, { userId: req.payload.userId });
      joinedAt = Date.now();
      console.log(`JOINED ${joinedAt}`);
    }
    const sug = host.inbox.find((m) => m.type === T.SUGGESTION_RECEIVED);
    if (sug) {
      host.inbox.splice(host.inbox.indexOf(sug), 1);
      host.send(T.APPROVE_SUGGESTION, Schemas.ApproveSuggestion, { suggestionId: sug.payload.suggestionId });
    }
    if (joinedAt) {
      const elapsed = (Date.now() - joinedAt) / 1000;
      const due = script.filter((s) => s.at <= elapsed);
      script = script.filter((s) => s.at > elapsed);
      due.forEach((s) => s.run());
    }
    await sleep(250);
  }
  host.send(T.LEAVE_ROOM, null, null);
  host.close();
}

/**
 * Joins a room (e.g. created by the app) and reports what a guest sees. After 20 s it suggests a
 * track. If the host hands it the room, it plays a new track and, 25 s later, removes the others
 * with the app's "removed" reason code — exercising host transfer and kick from the app's side.
 */
async function guestScenario(code: string, seconds: number) {
  const guest = await Bot.open("guest", `room=${code}`);
  guest.send(T.JOIN_ROOM, Schemas.JoinRoom, { roomCode: code, username: "Guest Bot" });
  const end = Date.now() + seconds * 1000;
  let suggested = false;
  let myId = "";
  let others: string[] = [];
  let becameHostAt = 0;
  let kicked = false;
  let lastPing = Date.now();
  while (Date.now() < end && !guest.closed) {
    for (const m of guest.inbox.splice(0)) {
      if (m.type === T.JOIN_APPROVED) {
        myId = m.payload.userId;
        others = (m.payload.state?.users ?? []).map((u: { userId: string }) => u.userId).filter((id: string) => id !== myId);
      } else if (m.type === T.USER_JOINED && m.payload.userId !== myId) {
        others.push(m.payload.userId);
      } else if (m.type === T.HOST_CHANGED && m.payload.newHostId === myId && !becameHostAt) {
        becameHostAt = Date.now();
        console.log("BOT_IS_HOST");
        guest.send(T.PLAYBACK_ACTION, Schemas.PlaybackAction, play(A.CHANGE_TRACK, MAPS, 0));
        guest.send(T.PLAYBACK_ACTION, Schemas.PlaybackAction, play(A.PLAY, MAPS, 0));
      }
    }
    if (!suggested && myId && Date.now() - t0 > 20_000) {
      guest.send(T.SUGGEST_TRACK, Schemas.SuggestTrack, { trackInfo: MAPS });
      suggested = true;
    }
    if (becameHostAt && !kicked && Date.now() - becameHostAt > 25_000) {
      for (const id of others) guest.send(T.KICK_USER, Schemas.KickUser, { userId: id, reason: "removed" });
      kicked = true;
      console.log("BOT_KICKED_OTHERS");
    }
    if (Date.now() - lastPing > 60_000) {
      guest.send(T.PING, Schemas.Ping, { clientTime: Date.now(), sequence: 1 });
      lastPing = Date.now();
    }
    await sleep(250);
  }
  if (!guest.closed) {
    guest.send(T.LEAVE_ROOM, null, null);
    guest.close();
  }
}

const [mode, arg1, arg2] = process.argv.slice(2);
const run =
  mode === "server"
    ? serverScenario()
    : mode === "host"
      ? hostScenario(Number(arg1 ?? 180))
      : mode === "guest" && arg1
        ? guestScenario(arg1.toUpperCase(), Number(arg2 ?? 180))
        : Promise.reject(new Error("usage: live-bot.ts server | host [seconds] | guest CODE [seconds]"));
run.catch((e) => {
  console.error(`ERROR: ${e.message}`);
  process.exitCode = 1;
}).finally(() => setTimeout(() => process.exit(), 500));
