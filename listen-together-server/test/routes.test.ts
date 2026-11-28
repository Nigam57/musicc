// Neuma Listen Together server tests.
// Port of MetrolistGroup/metroserver (https://github.com/MetrolistGroup/metroserver),
// licensed under GPL-3.0. See LICENSE in this directory.

import { SELF } from "cloudflare:test";
import { describe, expect, it } from "vitest";
import { MAX_MESSAGE_BYTES, ROOM_CODE_PATTERN, SERVER_VERSION } from "../src/constants";
import { gunzip, MessageTooLargeError } from "../src/codec";
import { generateRoomCode, normalizeRoomCode } from "../src/index";
import { decode, encode, Schemas } from "../src/proto";
import { gzip, track } from "./helpers";

const BASE = "https://neuma-rooms.test";

describe("HTTP routes", () => {
  it("serves assetlinks.json", async () => {
    const res = await SELF.fetch(`${BASE}/.well-known/assetlinks.json`);
    expect(res.status).toBe(200);
    expect(res.headers.get("Content-Type")).toBe("application/json");
    const body = (await res.json()) as Array<{ relation: string[]; target: Record<string, unknown> }>;
    expect(body[0]!.relation).toEqual(["delegate_permission/common.handle_all_urls"]);
    expect(body[0]!.target).toEqual({
      namespace: "android_app",
      package_name: "com.neuma.app",
      sha256_cert_fingerprints: [
        "BA:E7:75:08:15:8E:E6:0E:F0:E1:53:4F:29:B9:58:55:2F:10:C8:0A:1A:31:38:9F:65:37:0D:84:60:86:8F:48",
      ],
    });
  });

  it("serves health", async () => {
    const res = await SELF.fetch(`${BASE}/health`);
    expect(res.status).toBe(200);
    expect(await res.json()).toEqual({ ok: true, version: SERVER_VERSION });
  });

  it("serves the invite page", async () => {
    const res = await SELF.fetch(`${BASE}/listen?code=abc234`);
    expect(res.status).toBe(200);
    expect(res.headers.get("Content-Type")).toContain("text/html");
    const html = await res.text();
    expect(html).toContain('<meta name="robots" content="noindex">');
    expect(html).toContain('href="neuma://listen?code=ABC234"');
    expect(html).toContain('href="https://github.com/Nigam57/musicc/releases/latest"');
    expect(html).toContain("Open in Neuma");
    expect(html).toContain("Get Neuma");
    expect(html).toContain("ABC234");
    expect(html).toContain("<svg");
    expect(html).not.toMatch(/gradient|https?:\/\/fonts\./i);
  });

  it("does not echo invalid invite codes", async () => {
    const html = await (await SELF.fetch(`${BASE}/listen?code=<script>`)).text();
    expect(html).not.toContain("<script>alert");
    expect(html).not.toContain("neuma://listen");
    expect(html).toContain("Get Neuma");
  });

  it("returns 404 for everything else", async () => {
    expect((await SELF.fetch(`${BASE}/`)).status).toBe(404);
    expect((await SELF.fetch(`${BASE}/nope`)).status).toBe(404);
    expect((await SELF.fetch(`${BASE}/health`, { method: "POST" })).status).toBe(404);
  });

  it("requires a WebSocket upgrade on /ws", async () => {
    expect((await SELF.fetch(`${BASE}/ws?create=1`)).status).toBe(426);
  });
});

describe("room codes", () => {
  it("generates codes from the unambiguous alphabet", () => {
    for (let i = 0; i < 200; i++) expect(generateRoomCode()).toMatch(ROOM_CODE_PATTERN);
  });

  it("normalizes input case-insensitively", () => {
    expect(normalizeRoomCode(" abc234 ")).toBe("ABC234");
    expect(normalizeRoomCode("ABC10O")).toBeNull();
    expect(normalizeRoomCode("ABCDE")).toBeNull();
    expect(normalizeRoomCode(null)).toBeNull();
  });
});

describe("protobuf codec", () => {
  it("round-trips nested and negative values", () => {
    const payload = {
      action: "change_track",
      trackId: "id",
      position: -5,
      trackInfo: track("ü-ñ", "Grüße 🎵"),
      insertNext: true,
      queue: [track("a"), track("b")],
      queueTitle: "",
      volume: 0.5,
      serverTime: 1_764_000_000_123,
      revision: 2 ** 52,
      capturedAtServerTime: 0,
    };
    const decoded = decode(Schemas.PlaybackAction, encode(Schemas.PlaybackAction, payload));
    expect(decoded).toEqual(payload);
  });

  it("skips unknown fields", () => {
    // field 15 (varint) and field 16 (length-delimited) are unknown to Ping.
    const bytes = new Uint8Array([0x08, 0x2a, 0x78, 0x01, 0x82, 0x01, 0x02, 0x61, 0x62, 0x10, 0x07]);
    expect(decode(Schemas.Ping, bytes)).toEqual({ clientTime: 42, sequence: 7 });
  });

  it("gunzips payloads and enforces the size limit", async () => {
    const raw = new TextEncoder().encode("x".repeat(5000));
    expect(new TextDecoder().decode(await gunzip(await gzip(raw)))).toBe("x".repeat(5000));
    const bomb = await gzip(new Uint8Array(MAX_MESSAGE_BYTES + 1));
    await expect(gunzip(bomb)).rejects.toBeInstanceOf(MessageTooLargeError);
  });
});
