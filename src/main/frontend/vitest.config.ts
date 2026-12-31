import { defineConfig } from "vitest/config";

export default defineConfig({
  esbuild: {
    jsx: "automatic",
    jsxImportSource: "@tiendanube/nube-sdk-jsx",
  },
  define: {
    __APP_ORIGIN__: JSON.stringify("https://app.test"),
    __CASHBACK_CHECKOUT_ENABLED__: JSON.stringify(false),
    __CASHBACK_APP_ID__: JSON.stringify(""),
    __CASHBACK_API_BASE__: JSON.stringify(""),
  },
  test: {
    globals: true,
    environment: "node",
  },
});
