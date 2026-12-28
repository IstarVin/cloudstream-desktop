import { describe, expect, it } from "vite-plus/test";
import type { ConvertInfo } from "../types";
import { codecName, mediaParts, probedDetails, streamRange } from "./media";

describe("media details", () => {
  it("words a picture and its sound", () => {
    expect(mediaParts({ range: "DOLBY_VISION", lang: "eng", channels: 6, codec: "eac3" })).toEqual([
      "Dolby Vision",
      "English",
      "5.1",
      "E-AC3",
    ]);
  });

  it("leaves out what isn't known", () => {
    expect(mediaParts({ lang: "und", channels: 0, codec: "something" })).toEqual([]);
    expect(mediaParts({ channels: 2 })).toEqual(["Stereo"]);
  });

  it("reads codecs as manifests write them", () => {
    expect(codecName('audio/mp4;codecs="ec-3"')).toBe("E-AC3");
    expect(codecName("mp4a.40.2")).toBe("AAC");
    expect(codecName("ac-3")).toBe("AC3");
    expect(codecName(undefined)).toBeNull();
    expect(mediaParts({ channels: "16/JOC", codec: "ec-3" })).toEqual(["Atmos", "E-AC3"]);
  });

  it("tells the range from the codec, then the transfer", () => {
    expect(streamRange("dvh1.05.06,ec-3", "PQ")).toBe("DOLBY_VISION");
    expect(streamRange("hvc1.2.4.L150", "PQ")).toBe("HDR10");
    expect(streamRange("hvc1.2.4.L150", "HLG")).toBe("HLG");
    expect(streamRange("avc1.640028", null)).toBeNull();
  });

  it("takes a probed file's chosen track, else its default one", () => {
    const track = (index: number, lang: string, isDefault: boolean) => ({
      index,
      codec: "aac",
      channels: 2,
      lang,
      default: isDefault,
      auxiliary: false,
    });
    const info: ConvertInfo = {
      duration: 1,
      offset: 10,
      audio: [track(0, "hin", false), track(1, "eng", true)],
      videoRange: "HDR10",
    };
    expect(probedDetails(info)).toMatchObject({ range: "HDR10", lang: "eng" });
    expect(probedDetails(info, 0)).toMatchObject({ lang: "hin" });
    expect(probedDetails({ ...info, audio: [] }).codec).toBeUndefined();
  });
});
