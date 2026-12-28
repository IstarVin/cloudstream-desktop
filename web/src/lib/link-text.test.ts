import { describe, expect, it } from "vite-plus/test";
import { count, linkLabel, recordText, streamType, trackName } from "./link-text";

describe("link text", () => {
  it("names stream types in plain words", () => {
    expect(["M3U8", "VIDEO", "DASH", "TORRENT", "MAGNET", "OTHER"].map(streamType)).toEqual([
      "HLS",
      "Direct file",
      "DASH",
      "Torrent",
      "Torrent",
      "OTHER",
    ]);
  });

  it("words a source's record so it stands on its own", () => {
    expect(recordText({ successes: 0, failures: 0 })).toBe("Not tried yet");
    expect(recordText({ successes: 1, failures: 0 })).toBe("Worked 1 of 1 times");
    expect(recordText({ successes: 2, failures: 3 })).toBe("Worked 2 of 5 times");
  });

  it("uses the singular for one", () => {
    expect([count(1, "link"), count(0, "source"), count(4, "source")]).toEqual([
      "1 link",
      "0 sources",
      "4 sources",
    ]);
  });

  it("never leaves a track blank", () => {
    expect(trackName(null, null, 1)).toBe("Audio 1");
    expect(trackName("  ", "und", 2)).toBe("Audio 2");
    expect(trackName("", "", 1, "Subtitle")).toBe("Subtitle 1");
    expect(trackName("Director", null, 1)).toBe("Director");
    expect(trackName(null, "not a tag", 1)).toBe("not a tag");
  });

  it("names a track's language in words, once", () => {
    expect(trackName(null, "en", 1)).toBe("English");
    expect(trackName("en", "en", 1)).toBe("English");
    expect(trackName("Commentary", "ja", 1)).toBe("Japanese · Commentary");
    expect(trackName("English 5.1", "en", 1)).toBe("English 5.1");
    expect(trackName(null, "jpn", 1)).toBe("Japanese");
    expect(trackName(null, "fre", 1)).toBe("French");
  });

  it("tells a language's variants apart", () => {
    expect(trackName(null, "es-419", 1)).toBe("Spanish (Latin America)");
    expect(trackName("Spanish", "es-ES", 1)).toBe("Spanish (Spain)");
    expect(trackName("English [SDH]", "en-US", 1)).toBe("English [SDH]");
  });

  it("labels a link by what its name adds to the source", () => {
    const label = (name: string) => linkLabel({ source: "Vid", name });
    expect(
      ["Vid", "Vid Sub", "Vid · H.265 · 8.4 GB", "Vid - Dub", "VidCloud", "Server 1"].map(label),
    ).toEqual(["", "Sub", "H.265 · 8.4 GB", "Dub", "VidCloud", "Server 1"]);
  });
});
