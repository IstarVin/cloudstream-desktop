/** How good a release is, which decides how its badge looks. */
export type QualityTier = "top" | "standard" | "poor";

/** Cloudstream's `SearchQuality` names, in lower case. */
const QUALITIES: Record<string, [string, QualityTier]> = {
  fourk: ["4K", "top"],
  uhd: ["4K", "top"],
  hdr: ["HDR", "top"],
  blueray: ["Blu-ray", "standard"],
  hd: ["HD", "standard"],
  hq: ["HQ", "standard"],
  webrip: ["WebRip", "standard"],
  dvd: ["DVD", "standard"],
  sd: ["SD", "standard"],
  sdr: ["SDR", "standard"],
  hdcam: ["HD Cam", "poor"],
  cam: ["Cam", "poor"],
  camrip: ["Cam", "poor"],
  telesync: ["TS", "poor"],
  telecine: ["TC", "poor"],
  workprint: ["Workprint", "poor"],
};

/** A title's quality as its poster says it. Anything unknown is shown as it came. */
export function qualityBadge(quality: string): { label: string; tier: QualityTier } {
  const [label, tier] = QUALITIES[quality.toLowerCase()] ?? [quality, "standard"];
  return { label, tier };
}
