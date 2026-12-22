import { defineConfig } from "@playwright/test";

export default defineConfig({
  testDir: "./tests/e2e-ui",
  timeout: 30_000,
  retries: 0,
  use: {
    baseURL: process.env.GATEWAY_URL ?? "http://127.0.0.1:8083",
    headless: true,
    channel: process.env.PW_CHANNEL || "chrome",
  },
});
