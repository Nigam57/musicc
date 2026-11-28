// Neuma Listen Together server — port of MetrolistGroup/metroserver (GPL-3.0). See LICENSE.
import { cloudflareTest } from "@cloudflare/vitest-pool-workers";
import { defineConfig } from "vitest/config";

export default defineConfig({
  plugins: [cloudflareTest({ wrangler: { configPath: "./wrangler.jsonc" } })],
  test: {
    // Room tests share Durable Object state through real WebSockets; keep them serial.
    fileParallelism: false,
  },
});
