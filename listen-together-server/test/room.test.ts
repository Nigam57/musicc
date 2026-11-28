// Neuma Listen Together server tests.
// Port of MetrolistGroup/metroserver (https://github.com/MetrolistGroup/metroserver),
// licensed under GPL-3.0. See LICENSE in this directory.

import { evictDurableObject, runDurableObjectAlarm, runInDurableObject } from "cloudflare:test";
import { describe, expect, it } from "vitest";
import { Actions, MessageTypes as T, ROOM_CODE_PATTERN, ROOM_CREATES_PER_IP } from "../src/constants";
import { Schemas } from "../src/proto";
import { advanceRoomClock, createRoom, freshIp, joinRoom, roomStub, TestClient, track } from "./helpers";

describe("room lifecycle", () => {
  it("creates a room and joins a guest after host approval", async () => {
    const host = await createRoom("Alice");
    expect(host.code).toMatch(ROOM_CODE_PATTERN);
    expect(host.sessionToken).toHaveLength(64);

    const guestSocket = await TestClient.open(`/ws?room=${host.code.toLowerCase()}`);
    await guestSocket.send(T.JOIN_ROOM, Schemas.JoinRoom, { roomCode: host.code.toLowerCase(), username: "  Bob\u0007  " });
    const request = await host.client.next(T.JOIN_REQUEST);
    expect(request.username).toBe("Bob");
    expect(await guestSocket.received(T.JOIN_APPROVED, 50)).toBe(false);

    await host.client.send(T.APPROVE_JOIN, Schemas.ApproveJoin, { userId: request.userId });
    const approved = await guestSocket.next(T.JOIN_APPROVED);
    expect(approved.roomCode).toBe(host.code);
    expect(approved.userId).toBe(request.userId);
    expect(approved.sessionToken).toHaveLength(64);
    expect(approved.state.hostId).toBe(host.userId);
    expect(approved.state.users.map((u: { username: string }) => u.username)).toEqual(["Alice", "Bob"]);
    const joined = await host.client.next(T.USER_JOINED);
    expect(joined).toMatchObject({ userId: request.userId, username: "Bob" });
  });

  it("rejects a join and keeps the guest out", async () => {
    const host = await createRoom();
    const guest = await TestClient.open(`/ws?room=${host.code}`);
    await guest.send(T.JOIN_ROOM, Schemas.JoinRoom, { roomCode: host.code, username: "Eve" });
    const request = await host.client.next(T.JOIN_REQUEST);
    await host.client.send(T.REJECT_JOIN, Schemas.RejectJoin, { userId: request.userId, reason: "" });
    expect((await guest.next(T.JOIN_REJECTED)).reason).toBe("Join request rejected by host");
    await guest.send(T.REQUEST_SYNC, null, null);
    await guest.nextError("not_in_room");
  });

  it("broadcasts host playback with server_time and revision, and rejects guest actions", async () => {
    const host = await createRoom();
    const guest = await joinRoom(host, "Bob");

    await host.client.send(T.PLAYBACK_ACTION, Schemas.PlaybackAction, {
      action: Actions.CHANGE_TRACK,
      trackInfo: track("t1"),
      queue: [track("t2"), track("t3")],
    });
    const change = await guest.client.next(T.SYNC_PLAYBACK);
    expect(change.action).toBe(Actions.CHANGE_TRACK);
    expect(change.trackInfo.id).toBe("t1");
    expect(change.queue.map((t: { id: string }) => t.id)).toEqual(["t2", "t3"]);
    expect(change.serverTime).toBeGreaterThan(0);
    expect(change.revision).toBeGreaterThan(0);
    expect((await guest.client.next(T.BUFFER_WAIT)).waitingFor).toEqual([guest.userId]);

    await host.client.send(T.PLAYBACK_ACTION, Schemas.PlaybackAction, { action: Actions.PLAY, trackId: "t1", position: 1500 });
    const play = await guest.client.next(T.SYNC_PLAYBACK);
    expect(play).toMatchObject({ action: Actions.PLAY, trackId: "t1", position: 1500 });
    expect(play.revision).toBeGreaterThan(change.revision);
    expect(play.serverTime).toBeGreaterThanOrEqual(change.serverTime);
    // The host is not echoed its own actions.
    expect(await host.client.received(T.SYNC_PLAYBACK)).toBe(false);

    await guest.client.send(T.PLAYBACK_ACTION, Schemas.PlaybackAction, { action: Actions.PAUSE, position: 10 });
    await guest.client.nextError("not_host");

    // Buffer barrier: the guest gets the live anchor and completion; the host learns the barrier finished.
    await guest.client.send(T.BUFFER_READY, Schemas.BufferReady, { trackId: "t1" });
    expect((await guest.client.next(T.SYNC_PLAYBACK)).action).toBe(Actions.SEEK);
    expect((await guest.client.next(T.SYNC_PLAYBACK)).action).toBe(Actions.PLAY);
    expect((await guest.client.next(T.BUFFER_COMPLETE)).trackId).toBe("t1");
    expect((await host.client.next(T.BUFFER_COMPLETE)).trackId).toBe("t1");

    await guest.client.send(T.REQUEST_SYNC, null, null);
    const sync = await guest.client.next(T.SYNC_STATE);
    expect(sync.currentTrack.id).toBe("t1");
    expect(sync.isPlaying).toBe(true);
    expect(sync.position).toBeGreaterThanOrEqual(1500);
    expect(sync.revision).toBe(play.revision);
  });

  it("times out the buffer barrier for a guest that never reports ready", async () => {
    const host = await createRoom();
    const bob = await joinRoom(host, "Bob");
    await host.client.send(T.PLAYBACK_ACTION, Schemas.PlaybackAction, { action: Actions.CHANGE_TRACK, trackInfo: track("slow") });
    await bob.client.next(T.BUFFER_WAIT);
    expect(await host.client.received(T.BUFFER_COMPLETE, 50)).toBe(false);
    await advanceRoomClock(host.code, 11_000);
    await host.client.send(T.PING, Schemas.Ping, { clientTime: 1, sequence: 1 });
    expect((await host.client.next(T.BUFFER_COMPLETE)).trackId).toBe("slow");
    expect((await bob.client.next(T.BUFFER_COMPLETE)).trackId).toBe("slow");
  });

  it("delivers the host's play anchor right after a guest's buffer_ready (live-bot sequence)", async () => {
    const host = await createRoom();
    const guest = await joinRoom(host, "Guest Bot");
    const sugar = { ...track("09R8_2nJtjg", "Sugar"), thumbnail: "https://i.ytimg.com/vi/09R8_2nJtjg/hqdefault.jpg" };
    const action = (name: string, position: number) => ({ action: name, trackId: sugar.id, position, trackInfo: sugar, volume: 1 });
    await host.client.send(T.PLAYBACK_ACTION, Schemas.PlaybackAction, action(Actions.CHANGE_TRACK, 0));
    expect((await guest.client.next(T.SYNC_PLAYBACK)).action).toBe(Actions.CHANGE_TRACK);
    // Sent back to back without waiting, exactly like tools/live-bot.ts; the host never reports buffer_ready.
    await guest.client.send(T.BUFFER_READY, Schemas.BufferReady, { trackId: sugar.id });
    await host.client.send(T.PLAYBACK_ACTION, Schemas.PlaybackAction, action(Actions.PLAY, 1000));

    const seen: string[] = [];
    for (;;) {
      const msg = await guest.client.next(T.SYNC_PLAYBACK);
      seen.push(msg.action);
      if (msg.action === Actions.PLAY && msg.position >= 1000) break;
    }
    // The buffer_ready reply (live seek + pause while paused) may precede the host's PLAY; nothing is held back.
    expect([["play"], ["seek", "pause", "play"]]).toContainEqual(seen);
    expect((await host.client.next(T.BUFFER_COMPLETE)).trackId).toBe(sugar.id);
  });

  it("completes the buffer barrier when a waiting guest disconnects", async () => {
    const host = await createRoom();
    const bob = await joinRoom(host, "Bob");
    const carol = await joinRoom(host, "Carol");
    await host.client.send(T.PLAYBACK_ACTION, Schemas.PlaybackAction, { action: Actions.CHANGE_TRACK, trackInfo: track("bd") });
    expect((await host.client.next(T.BUFFER_WAIT)).waitingFor.sort()).toEqual([bob.userId, carol.userId].sort());
    await bob.client.send(T.BUFFER_READY, Schemas.BufferReady, { trackId: "bd" });
    await bob.client.next(T.BUFFER_COMPLETE);
    expect(await host.client.received(T.BUFFER_COMPLETE, 50)).toBe(false);
    carol.client.close();
    expect((await host.client.next(T.BUFFER_COMPLETE)).trackId).toBe("bd");
  });

  it("kicks a member", async () => {
    const host = await createRoom();
    const bob = await joinRoom(host, "Bob");
    const carol = await joinRoom(host, "Carol");
    await bob.client.next(T.USER_JOINED);

    await host.client.send(T.KICK_USER, Schemas.KickUser, { userId: bob.userId, reason: "" });
    expect((await bob.client.next(T.KICKED)).reason).toBe("You have been kicked from the room");
    expect(await bob.client.waitClosed()).toBe(4003);
    expect((await host.client.next(T.USER_LEFT)).userId).toBe(bob.userId);
    expect((await carol.client.next(T.USER_LEFT)).userId).toBe(bob.userId);

    // A kicked member's session is revoked.
    const again = await TestClient.open(`/ws?room=${host.code}`);
    await again.send(T.RECONNECT, Schemas.Reconnect, { sessionToken: bob.sessionToken });
    await again.nextError("session_not_found");

    await carol.client.send(T.KICK_USER, Schemas.KickUser, { userId: host.userId });
    await carol.client.nextError("not_host");
  });

  it("promotes the longest-connected member when the host is gone for 30 s, then the host reclaims", async () => {
    const host = await createRoom("Alice");
    const bob = await joinRoom(host, "Bob");
    const carol = await joinRoom(host, "Carol");

    host.client.close();
    expect((await bob.client.next(T.USER_DISCONNECTED)).userId).toBe(host.userId);
    await carol.client.next(T.USER_DISCONNECTED);

    // Not due yet.
    await runDurableObjectAlarm(roomStub(host.code));
    expect(await bob.client.received(T.HOST_CHANGED, 50)).toBe(false);

    await advanceRoomClock(host.code, 31_000);
    expect(await runDurableObjectAlarm(roomStub(host.code))).toBe(true);
    const changed = await carol.client.next(T.HOST_CHANGED);
    expect(changed).toMatchObject({ newHostId: bob.userId, newHostName: "Bob" });
    await bob.client.next(T.HOST_CHANGED);

    await bob.client.send(T.PLAYBACK_ACTION, Schemas.PlaybackAction, { action: Actions.CHANGE_TRACK, trackInfo: track("x") });
    expect((await carol.client.next(T.SYNC_PLAYBACK)).trackInfo.id).toBe("x");

    // The original host returns with its session token and takes the seat back.
    const back = await TestClient.open(`/ws?room=${host.code}`);
    await back.send(T.RECONNECT, Schemas.Reconnect, { sessionToken: host.sessionToken });
    const reconnected = await back.next(T.RECONNECTED);
    expect(reconnected).toMatchObject({ roomCode: host.code, userId: host.userId, isHost: true });
    expect(reconnected.state.currentTrack.id).toBe("x");
    expect((await bob.client.next(T.HOST_CHANGED)).newHostId).toBe(host.userId);
    expect((await carol.client.next(T.USER_RECONNECTED)).userId).toBe(host.userId);
  });

  it("reconnects a guest with its session token", async () => {
    const host = await createRoom();
    const bob = await joinRoom(host, "Bob");

    bob.client.close();
    expect((await host.client.next(T.USER_DISCONNECTED)).userId).toBe(bob.userId);

    const bad = await TestClient.open(`/ws?room=${host.code}`);
    await bad.send(T.RECONNECT, Schemas.Reconnect, { sessionToken: "0".repeat(64) });
    await bad.nextError("session_not_found");

    const back = await TestClient.open(`/ws?room=${host.code}`);
    await back.send(T.RECONNECT, Schemas.Reconnect, { sessionToken: bob.sessionToken });
    const reconnected = await back.next(T.RECONNECTED);
    expect(reconnected).toMatchObject({ userId: bob.userId, isHost: false });
    expect(reconnected.state.users.find((u: { userId: string }) => u.userId === bob.userId).isConnected).toBe(true);
    expect((await host.client.next(T.USER_RECONNECTED)).userId).toBe(bob.userId);

    // After the 10-minute grace period the session is gone.
    back.close();
    await host.client.next(T.USER_DISCONNECTED);
    await advanceRoomClock(host.code, 10 * 60 * 1000 + 1000);
    await runDurableObjectAlarm(roomStub(host.code));
    expect((await host.client.next(T.USER_LEFT)).userId).toBe(bob.userId);
    const late = await TestClient.open(`/ws?room=${host.code}`);
    await late.send(T.RECONNECT, Schemas.Reconnect, { sessionToken: bob.sessionToken });
    await late.nextError("session_not_found");
  });

  it("inserts an approved suggestion next in the queue", async () => {
    const host = await createRoom();
    const bob = await joinRoom(host, "Bob");
    await host.client.send(T.PLAYBACK_ACTION, Schemas.PlaybackAction, {
      action: Actions.CHANGE_TRACK,
      trackInfo: track("now"),
      queue: [track("later")],
    });
    await bob.client.next(T.SYNC_PLAYBACK);

    await bob.client.send(T.SUGGEST_TRACK, Schemas.SuggestTrack, { trackInfo: track("sug", "Suggested") });
    const received = await host.client.next(T.SUGGESTION_RECEIVED);
    expect(received).toMatchObject({ fromUserId: bob.userId, fromUsername: "Bob" });
    expect(received.trackInfo.id).toBe("sug");

    await bob.client.send(T.SUGGEST_TRACK, Schemas.SuggestTrack, { trackInfo: track("sug") });
    await bob.client.nextError("duplicate_suggestion");

    await host.client.send(T.APPROVE_SUGGESTION, Schemas.ApproveSuggestion, { suggestionId: received.suggestionId });
    for (const client of [host.client, bob.client]) {
      const add = await client.next(T.SYNC_PLAYBACK);
      expect(add.action).toBe(Actions.QUEUE_ADD);
      expect(add.insertNext).toBe(true);
      expect(add.queue.map((t: { id: string }) => t.id)).toEqual(["sug", "later"]);
      expect(add.queue[0].suggestedBy).toBe("Bob");
    }
    const approved = await bob.client.next(T.SUGGESTION_APPROVED);
    expect(approved.suggestionId).toBe(received.suggestionId);

    await host.client.send(T.APPROVE_SUGGESTION, Schemas.ApproveSuggestion, { suggestionId: received.suggestionId });
    await host.client.nextError("suggestion_not_found");
  });

  it("deletes an empty room after 10 minutes", async () => {
    const host = await createRoom();
    await host.client.send(T.LEAVE_ROOM, null, null);
    await new Promise((r) => setTimeout(r, 50));
    await advanceRoomClock(host.code, 10 * 60 * 1000 + 1000);
    await runDurableObjectAlarm(roomStub(host.code));
    const late = await TestClient.open(`/ws?room=${host.code}`);
    expect((await late.next(T.ERROR)).code).toBe("room_not_found");
    expect(await late.waitClosed()).toBe(4004);
  });
});

describe("hibernation and eviction", () => {
  it("keeps room state and sockets across hibernation", async () => {
    const host = await createRoom();
    const bob = await joinRoom(host, "Bob");
    await host.client.send(T.PLAYBACK_ACTION, Schemas.PlaybackAction, {
      action: Actions.CHANGE_TRACK,
      trackInfo: track("h1"),
      queue: [track("h2")],
    });
    await bob.client.next(T.SYNC_PLAYBACK);
    await host.client.send(T.PLAYBACK_ACTION, Schemas.PlaybackAction, { action: Actions.PLAY, trackId: "h1", position: 1000 });
    const play = await bob.client.next(T.SYNC_PLAYBACK);
    // Playback-only changes are kept in the socket attachments, not in storage.
    await host.client.send(T.PLAYBACK_ACTION, Schemas.PlaybackAction, { action: Actions.PLAY, trackId: "h1", position: 1100 });
    const refresh = await bob.client.next(T.SYNC_PLAYBACK);
    expect(refresh.revision).toBeGreaterThan(play.revision);

    await evictDurableObject(roomStub(host.code));

    await bob.client.send(T.REQUEST_SYNC, null, null);
    const sync = await bob.client.next(T.SYNC_STATE);
    expect(sync.currentTrack.id).toBe("h1");
    expect(sync.isPlaying).toBe(true);
    expect(sync.queue.map((t: { id: string }) => t.id)).toEqual(["h2"]);
    expect(sync.position).toBeGreaterThanOrEqual(1000);

    // Attachments survived: the host is still recognised and revisions keep growing.
    await host.client.send(T.PLAYBACK_ACTION, Schemas.PlaybackAction, { action: Actions.PAUSE, trackId: "h1", position: 2000 });
    const pause = await bob.client.next(T.SYNC_PLAYBACK);
    expect(pause.revision).toBeGreaterThan(refresh.revision);
  });

  it("checkpoints playback when the last member disconnects", async () => {
    const host = await createRoom();
    const bob = await joinRoom(host, "Bob");
    await host.client.send(T.PLAYBACK_ACTION, Schemas.PlaybackAction, { action: Actions.CHANGE_TRACK, trackInfo: track("e1") });
    const change = await bob.client.next(T.SYNC_PLAYBACK);
    bob.client.close();
    await host.client.next(T.USER_DISCONNECTED);
    host.client.close();
    await new Promise((r) => setTimeout(r, 50));

    await evictDurableObject(roomStub(host.code), { webSockets: "close" });

    const back = await TestClient.open(`/ws?room=${host.code}`);
    await back.send(T.RECONNECT, Schemas.Reconnect, { sessionToken: bob.sessionToken });
    const reconnected = await back.next(T.RECONNECTED);
    expect(reconnected.userId).toBe(bob.userId);
    expect(reconnected.state.currentTrack.id).toBe("e1");
    expect(reconnected.state.revision).toBe(change.revision);
  });

  it("falls back to the 15-minute checkpoint after an eviction that drops every socket", async () => {
    const host = await createRoom();
    const bob = await joinRoom(host, "Bob");
    await host.client.send(T.PLAYBACK_ACTION, Schemas.PlaybackAction, { action: Actions.CHANGE_TRACK, trackInfo: track("c1") });
    await bob.client.next(T.SYNC_PLAYBACK);
    await advanceRoomClock(host.code, 16 * 60 * 1000);
    // Due for a checkpoint: this PLAY is written.
    await host.client.send(T.PLAYBACK_ACTION, Schemas.PlaybackAction, { action: Actions.PLAY, trackId: "c1", position: 5000 });
    const play = await bob.client.next(T.SYNC_PLAYBACK);
    // Inside the checkpoint window: kept in attachments only.
    await host.client.send(T.PLAYBACK_ACTION, Schemas.PlaybackAction, { action: Actions.PAUSE, trackId: "c1", position: 6000 });
    await bob.client.next(T.SYNC_PLAYBACK);

    await evictDurableObject(roomStub(host.code), { webSockets: "close" });

    const back = await TestClient.open(`/ws?room=${host.code}`);
    await back.send(T.RECONNECT, Schemas.Reconnect, { sessionToken: bob.sessionToken });
    const reconnected = await back.next(T.RECONNECTED);
    expect(reconnected.state.currentTrack.id).toBe("c1");
    expect(reconnected.state.isPlaying).toBe(true);
    expect(reconnected.state.revision).toBe(play.revision);
    const hostInfo = reconnected.state.users.find((u: { userId: string }) => u.userId === host.userId);
    expect(hostInfo.isConnected).toBe(false);
  });

  it("fits worst-case track metadata into the socket attachment", async () => {
    const host = await createRoom();
    const bob = await joinRoom(host, "Bob");
    const id = "\u65e5".repeat(200);
    const huge = {
      id,
      title: "\u97f3".repeat(200),
      artist: "\u697d".repeat(200),
      album: "\u76e4".repeat(200),
      duration: 1000,
      thumbnail: `https://example.com/${"x".repeat(2000)}`,
      suggestedBy: "",
    };
    await host.client.send(T.PLAYBACK_ACTION, Schemas.PlaybackAction, {
      action: Actions.CHANGE_TRACK,
      trackInfo: huge,
      queueTitle: "\u66f2".repeat(200),
    });
    const change = await bob.client.next(T.SYNC_PLAYBACK);

    // Hibernation drops the instance; the anchor must come back from the attachments.
    await evictDurableObject(roomStub(host.code));
    await bob.client.send(T.REQUEST_SYNC, null, null);
    const sync = await bob.client.next(T.SYNC_STATE);
    expect(sync.currentTrack.id).toBe(id);
    expect(sync.currentTrack.title).toHaveLength(80);
    expect(sync.revision).toBe(change.revision);
  });

  it("migrates rooms stored in the v1.0.0 layout", async () => {
    const code = "GCYX23";
    const token = "a".repeat(64);
    const digest = new Uint8Array(await crypto.subtle.digest("SHA-256", new TextEncoder().encode(token)));
    const tokenHash = Array.from(digest, (b) => b.toString(16).padStart(2, "0")).join("");
    const now = Date.now();
    await runInDurableObject(roomStub(code), async (_instance, state) => {
      await state.storage.put({
        meta: { code, createdAt: now, hostId: "u1", ownerId: "", hostDisconnectedAt: 0, emptySince: 0, settings: { autoApprove: false } },
        members: {
          u1: { userId: "u1", username: "Old", connected: true, joinedAt: now, connectedSince: now, lastSeen: now, tokenHash },
        },
        playback: {
          currentTrack: track("old1"),
          isPlaying: false,
          position: 42,
          lastUpdate: now,
          volume: 1,
          revision: 7,
          queueTitle: "",
          queueStart: 0,
        },
        queue: [track("old2")],
        pending: { joins: {}, suggestions: {}, notices: {} },
      });
    });
    const back = await TestClient.open(`/ws?room=${code}`);
    await back.send(T.RECONNECT, Schemas.Reconnect, { sessionToken: token });
    const reconnected = await back.next(T.RECONNECTED);
    expect(reconnected).toMatchObject({ roomCode: code, userId: "u1", isHost: true });
    expect(reconnected.state.currentTrack.id).toBe("old1");
    expect(reconnected.state.queue.map((t: { id: string }) => t.id)).toEqual(["old2"]);
    const keys = await runInDurableObject(roomStub(code), async (_instance, state) => [...(await state.storage.list()).keys()]);
    expect(keys.sort()).toEqual(["queue", "room"]);
  });
});

describe("limits and errors", () => {
  it("rate limits incoming messages per socket", async () => {
    const client = await TestClient.open("/ws?create=1");
    for (let i = 0; i < 31; i++) await client.send(T.PING, Schemas.Ping, { clientTime: i + 1, sequence: i + 1 });
    const error = await client.nextError("rate_limited");
    expect(error.message).toBeTruthy();
    const pongs = client.inbox.filter((m) => m.type === T.PONG);
    expect(pongs).toHaveLength(30);
    expect(pongs[0]!.payload.serverReceiveTime).toBeGreaterThan(0);
    expect(pongs[0]!.payload.sequence).toBe(1);
  });

  it("closes a socket that keeps exceeding the rate limit", async () => {
    const host = await createRoom();
    for (let burst = 0; burst < 3; burst++) {
      for (let i = 0; i < 31; i++) await host.client.send(T.PING, Schemas.Ping, { clientTime: 1, sequence: 1 });
      await host.client.nextError("rate_limited");
      // Start the next 10 s window in the object's clock.
      await advanceRoomClock(host.code, 10_500);
    }
    expect(await host.client.waitClosed()).toBe(1008);
  });

  it("limits room creation per IP per hour", async () => {
    const ip = freshIp();
    for (let i = 0; i < ROOM_CREATES_PER_IP; i++) {
      const room = await createRoom(`Host ${i}`, ip);
      room.client.close();
    }
    const blocked = await TestClient.open("/ws?create=1", ip);
    await blocked.send(T.CREATE_ROOM, Schemas.CreateRoom, { username: "One too many" });
    await blocked.nextError("rate_limited");
    const otherIp = await createRoom("Elsewhere");
    expect(otherIp.code).toMatch(ROOM_CODE_PATTERN);
  });

  it("answers unknown rooms with room_not_found and close 4004", async () => {
    const client = await TestClient.open("/ws?room=ZZZZZZ");
    expect((await client.next(T.ERROR)).code).toBe("room_not_found");
    expect(await client.waitClosed()).toBe(4004);

    const malformed = await TestClient.open("/ws?room=O0O0O0");
    expect((await malformed.next(T.ERROR)).code).toBe("room_not_found");
    expect(await malformed.waitClosed()).toBe(4004);
  });

  it("answers /ws without parameters with bad_request", async () => {
    const client = await TestClient.open("/ws");
    expect((await client.next(T.ERROR)).code).toBe("bad_request");
    expect(await client.waitClosed()).toBe(4000);
  });

  it("validates usernames", async () => {
    const client = await TestClient.open("/ws?create=1");
    await client.send(T.CREATE_ROOM, Schemas.CreateRoom, { username: " \u0001\u0002 " });
    await client.nextError("invalid_username");
    await client.send(T.CREATE_ROOM, Schemas.CreateRoom, { username: "x".repeat(40) });
    const created = await client.next(T.ROOM_CREATED);
    const guest = await TestClient.open(`/ws?room=${created.roomCode}`);
    await guest.send(T.JOIN_ROOM, Schemas.JoinRoom, { roomCode: created.roomCode, username: "y".repeat(40) });
    expect((await client.next(T.JOIN_REQUEST)).username).toHaveLength(32);
  });

  it("decodes gzip-compressed payloads", async () => {
    const host = await createRoom();
    const bob = await joinRoom(host, "Bob");
    await host.client.send(T.PLAYBACK_ACTION, Schemas.PlaybackAction, { action: Actions.CHANGE_TRACK, trackInfo: track("a") });
    await bob.client.next(T.SYNC_PLAYBACK);
    const queue = Array.from({ length: 200 }, (_, i) => track(`q${i}`, `A fairly long track title number ${i}`));
    await host.client.send(T.PLAYBACK_ACTION, Schemas.PlaybackAction, { action: Actions.SYNC_QUEUE, queue }, true);
    const synced = await bob.client.next(T.SYNC_PLAYBACK);
    expect(synced.action).toBe(Actions.SYNC_QUEUE);
    expect(synced.queue).toHaveLength(200);
    expect(synced.queue[199].title).toBe("A fairly long track title number 199");

    await host.client.send(T.PING, Schemas.Ping, { clientTime: 42, sequence: 7 }, true);
    expect((await host.client.next(T.PONG)).clientTime).toBe(42);
  });
});
