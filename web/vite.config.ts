import type { ClientRequest, IncomingMessage } from "node:http";
import adapter from "@sveltejs/adapter-static";
import { sveltekit } from "@sveltejs/kit/vite";
import { defineConfig, lazyPlugins } from "vite-plus";

// The Ktor server. In development `vp dev` proxies the API to it; in production Ktor serves the build.
const server = "http://127.0.0.1:6969";

/**
 * Drops the Origin of requests from the dev server's own pages. A server with CLOUDSTREAM_PUBLIC_ORIGIN set accepts only that
 * origin, so it would refuse them. Only for loopback pages: any other Origin goes through, for the server to refuse.
 */
function dropOwnOrigin(proxied: ClientRequest, request: IncomingMessage) {
  const { origin, host } = request.headers;
  if (!origin || !host || !/^(localhost|127\.0\.0\.1|\[::1\])(:\d+)?$/.test(host)) return;
  if (origin === `http://${host}`) proxied.removeHeader("origin");
}

export default defineConfig({
  build: {
    // The HLS and DASH playback engines are large, dynamically loaded dependencies.
    chunkSizeWarningLimit: 900,
  },
  fmt: {
    svelte: true,
  },
  lint: {
    jsPlugins: [{ name: "vite-plus", specifier: "vite-plus/oxlint-plugin" }],
    rules: { "vite-plus/prefer-vite-plus-imports": "error" },
    options: { typeAware: true, typeCheck: true },
  },
  server: {
    proxy: {
      "/api": {
        target: server,
        ws: true,
        configure: (proxy) => {
          proxy.on("proxyReq", dropOwnOrigin);
          proxy.on("proxyReqWs", dropOwnOrigin);
        },
      },
      "/proxy": server,
    },
  },
  plugins: lazyPlugins(() => [
    {
      // What the pages' bundle includes, with the licenses; the settings link to it. The service worker's build, which writes
      // to the same folder later, would leave only its own.
      name: "bundle-licenses",
      configEnvironment: (name: string) =>
        name === "client" ? { build: { license: { fileName: "licenses/web.txt" } } } : undefined,
    },
    sveltekit({
      compilerOptions: {
        // Force runes mode for the project, except for libraries. Can be removed in svelte 6.
        runes: ({ filename }) =>
          filename.split(/[/\\]/).includes("node_modules") ? undefined : true,
      },
      // A static SPA: Ktor serves these files and falls back to index.html for client-side routes.
      adapter: adapter({
        pages: "../server/src/main/resources/web",
        assets: "../server/src/main/resources/web",
        fallback: "index.html",
        strict: false,
      }),
    }),
  ]),
});
