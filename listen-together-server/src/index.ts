// Neuma Listen Together server.
// Port of MetrolistGroup/metroserver (https://github.com/MetrolistGroup/metroserver),
// licensed under GPL-3.0. See LICENSE in this directory.
//
// Worker entry: HTTP routes plus WebSocket routing to one Durable Object per room.

import {
  CLOSE_BAD_REQUEST,
  CLOSE_ROOM_NOT_FOUND,
  CLOSE_SERVER_ERROR,
  ROOM_CODE_ALPHABET,
  ROOM_CODE_LENGTH,
  ROOM_CODE_PATTERN,
} from "./constants";
import { assetLinksResponse, healthResponse, invitePage } from "./pages";
import { H_CLOSE, H_CODE, H_ERROR, H_ERROR_MESSAGE, H_IP, H_MODE } from "./room";

export { CreateLimiter } from "./limiter";
export { Room } from "./room";

/** Object that only delivers ERROR frames for upgrades that never reach a room. */
const REJECT_OBJECT = "!reject";
const CREATE_ATTEMPTS = 5;

export function generateRoomCode(): string {
  const limit = 256 - (256 % ROOM_CODE_ALPHABET.length);
  let code = "";
  while (code.length < ROOM_CODE_LENGTH) {
    for (const b of crypto.getRandomValues(new Uint8Array(16))) {
      if (b < limit && code.length < ROOM_CODE_LENGTH) code += ROOM_CODE_ALPHABET[b % ROOM_CODE_ALPHABET.length];
    }
  }
  return code;
}

export function normalizeRoomCode(raw: string | null): string | null {
  if (!raw) return null;
  const code = raw.trim().toUpperCase();
  return ROOM_CODE_PATTERN.test(code) ? code : null;
}

function notFound(): Response {
  return new Response("Not found", { status: 404, headers: { "Content-Type": "text/plain; charset=utf-8" } });
}

function forward(request: Request, headers: Record<string, string>): Request {
  const h = new Headers(request.headers);
  for (const [k, v] of Object.entries(headers)) h.set(k, v);
  return new Request(request.url, { method: "GET", headers: h });
}

function reject(env: Env, request: Request, code: string, message: string, closeCode: number): Promise<Response> {
  const stub = env.ROOMS.get(env.ROOMS.idFromName(REJECT_OBJECT));
  return stub.fetch(
    forward(request, { [H_MODE]: "reject", [H_ERROR]: code, [H_ERROR_MESSAGE]: message, [H_CLOSE]: String(closeCode) }),
  );
}

async function handleWebSocket(request: Request, env: Env, url: URL): Promise<Response> {
  if (request.headers.get("Upgrade")?.toLowerCase() !== "websocket") {
    return new Response("Expected a WebSocket upgrade", { status: 426, headers: { Upgrade: "websocket" } });
  }
  const ip = request.headers.get("CF-Connecting-IP") ?? "";

  if (url.searchParams.get("create") === "1") {
    for (let attempt = 0; attempt < CREATE_ATTEMPTS; attempt++) {
      const code = generateRoomCode();
      const stub = env.ROOMS.get(env.ROOMS.idFromName(code));
      const response = await stub.fetch(forward(request, { [H_MODE]: "create", [H_CODE]: code, [H_IP]: ip }));
      if (response.status !== 409) return response;
    }
    return reject(env, request, "server_error", "Could not allocate a room code; try again", CLOSE_SERVER_ERROR);
  }

  if (url.searchParams.has("room")) {
    const code = normalizeRoomCode(url.searchParams.get("room"));
    if (!code) return reject(env, request, "room_not_found", "Room not found", CLOSE_ROOM_NOT_FOUND);
    const stub = env.ROOMS.get(env.ROOMS.idFromName(code));
    return stub.fetch(forward(request, { [H_MODE]: "room", [H_CODE]: code, [H_IP]: ip }));
  }

  return reject(env, request, "bad_request", "Use /ws?create=1 or /ws?room=CODE", CLOSE_BAD_REQUEST);
}

export default {
  async fetch(request, env): Promise<Response> {
    const url = new URL(request.url);
    if (request.method !== "GET") return notFound();
    switch (url.pathname) {
      case "/ws":
        return handleWebSocket(request, env, url);
      case "/health":
        return healthResponse();
      case "/listen":
        return invitePage(normalizeRoomCode(url.searchParams.get("code")));
      case "/.well-known/assetlinks.json":
        return assetLinksResponse();
      default:
        return notFound();
    }
  },
} satisfies ExportedHandler<Env>;
