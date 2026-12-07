# Server 0.0.10

## Added

- Cloudflare checks that don't pass on their own: when a "Verify you are human" (Turnstile) checkbox stays unsolved for about 4 seconds, the server clicks it in Chromium, up to 3 times. This applies to the Cloudflare solve and to pages opened by a plugin's `WebViewResolver`. Turn it off with `chromium.auto_click = false` in `config.toml`.

## Fixed

- Browser-gated providers are less likely to be flagged as automated: Chromium now gets a software WebGL renderer when there is no GPU (containers, Xvfb), checks in background tabs see a focused page, and `WebViewResolver` no longer overrides the user agent with the library's default Windows/Chrome string, which contradicted the real platform and version. A user agent a plugin sets itself is still applied.

## Known issues

- A Cloudflare clearance replayed over plain HTTP can still be refused when Cloudflare ties it to the browser's TLS fingerprint.
