import { defineConfig } from "vitest/config";

export default defineConfig({
  esbuild: {
    jsx: "automatic",
  },
  test: {
    environment: "jsdom",
    globals: true,
    setupFiles: ["./apps/shared/test-setup.ts"],
    include: ["apps/**/*.test.{ts,tsx}"],
  },
});
