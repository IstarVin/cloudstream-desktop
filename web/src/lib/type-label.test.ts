import { describe, expect, it } from "vite-plus/test";
import { typeLabel } from "./type-label";

describe("typeLabel", () => {
  it("puts Cloudstream's type names in plain words, whatever their case", () => {
    expect(typeLabel("TvSeries")).toBe("Series");
    expect(typeLabel("TVSeries")).toBe("Series");
    expect(typeLabel("AsianDrama")).toBe("Asian drama");
    expect(typeLabel("AnimeMovie")).toBe("Anime movie");
  });

  it("leaves other tags alone", () => {
    expect(typeLabel("Slice of Life")).toBe("Slice of Life");
  });
});
