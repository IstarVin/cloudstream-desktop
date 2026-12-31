import { afterEach, describe, expect, it, vi } from "vite-plus/test";
import shared from "../../../testdata/episode-label-cases.json";
import {
  api,
  episodeLabel,
  formatTime,
  splitEpisodeLabel,
  titleHref,
  episodeMeta,
  seasonName,
} from "./api";
import { content } from "./nsfw.svelte";

describe("requests", () => {
  afterEach(() => {
    content.showNsfw = null;
    vi.unstubAllGlobals();
  });

  const serve = (...responses: Response[]) => {
    const fetch = vi.fn();
    for (const r of responses) fetch.mockResolvedValueOnce(r);
    vi.stubGlobal("fetch", fetch);
    return fetch;
  };

  it("reports an error page by its status, not as a parse error", async () => {
    serve(new Response("<html>Bad gateway</html>", { status: 502, statusText: "Bad Gateway" }));
    await expect(api.downloads()).rejects.toMatchObject({ message: "Bad Gateway", status: 502 });
  });

  it("notices a signed-out session whatever the body is", async () => {
    const window = new EventTarget();
    const expired = vi.fn();
    window.addEventListener("auth-expired", expired);
    vi.stubGlobal("window", window);
    serve(new Response("<html>Sign in</html>", { status: 401 }));
    await expect(api.downloads()).rejects.toMatchObject({ message: "HTTP 401", status: 401 });
    expect(expired).toHaveBeenCalledTimes(1);
  });

  it("puts this device's NSFW choice in the link to a file", () => {
    expect(api.downloadFileUrl(3)).toBe("/api/downloads/3/file");
    expect(api.downloadFileUrl(3, true)).toBe("/api/downloads/3/file?download=1");
    content.showNsfw = true;
    expect(api.downloadFileUrl(3)).toBe("/api/downloads/3/file?nsfw=1");
    expect(api.downloadFileUrl(3, true)).toBe("/api/downloads/3/file?download=1&nsfw=1");
  });

  it("has the server look for its tools again", async () => {
    const fetch = serve(new Response('{"enabled":true,"ytDlp":"1"}'));
    expect(await api.downloadTools()).toEqual({ enabled: true, ytDlp: "1" });
    expect(fetch.mock.calls[0]).toMatchObject(["/api/downloads/tools", { method: "POST" }]);
    expect(fetch).toHaveBeenCalledTimes(1);
  });

  it.each([404, 405])("reads the status from a server without that (%i)", async (status) => {
    const fetch = serve(
      new Response("", { status }),
      new Response('{"downloads":{"enabled":true,"aria2c":"1"}}'),
    );
    expect(await api.downloadTools()).toEqual({ enabled: true, aria2c: "1" });
    expect(fetch.mock.calls[1][0]).toBe("/api/status");
  });

  it("doesn't hide another failure behind the status", async () => {
    const fetch = serve(new Response('{"error":"Broken"}', { status: 500 }));
    await expect(api.downloadTools()).rejects.toMatchObject({ message: "Broken" });
    expect(fetch).toHaveBeenCalledTimes(1);
  });
});

describe("formatTime", () => {
  it("formats minutes and hours", () => {
    expect(formatTime(0)).toBe("0:00");
    expect(formatTime(65)).toBe("1:05");
    expect(formatTime(3725)).toBe("1:02:05");
  });

  it("treats bad input as zero", () => {
    expect(formatTime(NaN)).toBe("0:00");
    expect(formatTime(-3)).toBe("0:00");
  });
});

describe("episodeLabel", () => {
  it("combines season, episode and name", () => {
    expect(episodeLabel({ season: 1, episode: 3, name: "The Journey" }, 2)).toBe(
      "S1E3 · The Journey",
    );
    expect(episodeLabel({ season: null, episode: 7, name: null }, 6)).toBe("E7");
  });

  it("falls back to the position", () => {
    expect(episodeLabel({ season: null, episode: null, name: null }, 4)).toBe("Episode 5");
  });
});

describe("titleHref", () => {
  it("puts the provider URL in the query string", () => {
    expect(titleHref("Dulo", "https://dulo.mov/title/movie/1/?a=b&c")).toBe(
      "/title?provider=Dulo&url=https%3A%2F%2Fdulo.mov%2Ftitle%2Fmovie%2F1%2F%3Fa%3Db%26c",
    );
  });
});

describe("splitEpisodeLabel", () => {
  for (const c of shared) {
    it(JSON.stringify(c.label), () => {
      expect(splitEpisodeLabel(c.label)).toEqual({ number: c.number, name: c.name });
    });
  }
});

describe("episodeMeta", () => {
  const episode = {
    runtime: 58,
    date: null,
    progress: { position: 190, duration: 600, watched: false },
  };

  it("says how much is left, but not for what is playing", () => {
    expect(episodeMeta(episode)).toBe("6:50 left · 58 min");
    expect(episodeMeta(episode, false)).toBe("58 min");
  });

  it("says that an episode still to come airs then", () => {
    const date = 2_000_000_000_000;
    const day = new Date(date).toLocaleDateString();
    const unseen = { runtime: null, date, progress: null };
    expect(episodeMeta(unseen, true, date - 1)).toBe(`Airs ${day}`);
    expect(episodeMeta(unseen, true, date + 1)).toBe(day);
  });
});

describe("seasonName", () => {
  it("takes the source's name, else the number it shows", () => {
    const seasons = [
      { season: 1, name: "The Stone", displaySeason: null },
      { season: 2, name: null, displaySeason: 5 },
    ];
    expect(seasonName(seasons, 1)).toBe("The Stone");
    expect(seasonName(seasons, 2)).toBe("Season 5");
    expect(seasonName(seasons, 3)).toBe("Season 3");
    expect(seasonName([], 0)).toBe("Episodes");
  });
});
