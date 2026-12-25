import { describe, expect, it } from "vite-plus/test";
import { stopsDash } from "./dash-errors";

const download = (code: number, mediaType: string) => ({
  code,
  message: "https://cdn.example/1.m4s is not available",
  data: { request: { mediaType }, response: {} },
});

describe("stopsDash", () => {
  it("plays on without the clock server, an XLink or a readable subtitle", () => {
    for (const code of [12, 16, 29, 33]) expect(stopsDash({ code, message: "" })).toBe(false);
  });

  it("plays on without a subtitle segment", () => {
    expect(stopsDash(download(27, "text"))).toBe(false);
    expect(stopsDash(download(28, "text"))).toBe(false);
  });

  it("stops without picture, sound or a manifest", () => {
    expect(stopsDash(download(27, "video"))).toBe(true);
    expect(stopsDash(download(28, "audio"))).toBe(true);
    expect(stopsDash({ code: 25, message: "manifest", data: null })).toBe(true);
  });

  it("stops for errors it knows nothing about", () => {
    expect(stopsDash("download")).toBe(true);
    expect(stopsDash(undefined)).toBe(true);
    expect(stopsDash({ message: "no code" })).toBe(true);
  });
});
