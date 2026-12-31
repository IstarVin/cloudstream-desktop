import { describe, expect, it } from "vite-plus/test";
import { qualityBadge } from "./quality-label";

describe("qualityBadge", () => {
  it("puts Cloudstream's quality names in the usual words", () => {
    expect(qualityBadge("BlueRay")).toEqual({ label: "Blu-ray", tier: "standard" });
    expect(qualityBadge("FourK")).toEqual({ label: "4K", tier: "top" });
    expect(qualityBadge("UHD")).toEqual({ label: "4K", tier: "top" });
  });

  it("sets apart copies filmed or taken from a cinema", () => {
    expect(qualityBadge("HdCam")).toEqual({ label: "HD Cam", tier: "poor" });
    expect(qualityBadge("Telesync")).toEqual({ label: "TS", tier: "poor" });
  });

  it("leaves unknown names alone", () => {
    expect(qualityBadge("IMAX")).toEqual({ label: "IMAX", tier: "standard" });
  });
});
