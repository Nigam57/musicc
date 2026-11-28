// Neuma Listen Together server.
// Port of MetrolistGroup/metroserver (https://github.com/MetrolistGroup/metroserver),
// licensed under GPL-3.0. See LICENSE in this directory.
//
// Envelope framing. Clients may gzip payloads (Envelope.compressed); the
// server always replies uncompressed, which every client accepts.

import { MAX_MESSAGE_BYTES } from "./constants";
import { decode, encode, Schemas, type Envelope, type Schema } from "./proto";

export class MessageTooLargeError extends Error {}

export function encodeEnvelope(type: string, schema: Schema | null, payload: object | null): Uint8Array {
  const bytes = schema && payload ? encode(schema, payload) : new Uint8Array(0);
  return encode(Schemas.Envelope, { type, payload: bytes, compressed: false });
}

/** Gunzips `data`, refusing output larger than `limit` bytes. */
export async function gunzip(data: Uint8Array, limit = MAX_MESSAGE_BYTES): Promise<Uint8Array> {
  const stream = new DecompressionStream("gzip");
  const writer = stream.writable.getWriter();
  // Errors surface through the reader; the writer promises are only observed to avoid unhandled rejections.
  writer.write(data).catch(() => {});
  writer.close().catch(() => {});
  const reader = stream.readable.getReader();
  const chunks: Uint8Array[] = [];
  let total = 0;
  for (;;) {
    const { done, value } = await reader.read();
    if (done) break;
    total += value.byteLength;
    if (total > limit) {
      await reader.cancel().catch(() => {});
      throw new MessageTooLargeError();
    }
    chunks.push(value);
  }
  if (chunks.length === 1) return chunks[0]!;
  const out = new Uint8Array(total);
  let offset = 0;
  for (const chunk of chunks) {
    out.set(chunk, offset);
    offset += chunk.byteLength;
  }
  return out;
}

/** Decodes an incoming frame into its type and (decompressed) payload bytes. */
export async function decodeEnvelope(data: ArrayBuffer | Uint8Array): Promise<{ type: string; payload: Uint8Array }> {
  const bytes = data instanceof Uint8Array ? data : new Uint8Array(data);
  const env = decode<Envelope>(Schemas.Envelope, bytes);
  const payload = env.compressed && env.payload.length > 0 ? await gunzip(env.payload) : env.payload;
  return { type: env.type, payload };
}
