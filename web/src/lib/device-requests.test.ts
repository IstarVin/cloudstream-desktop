import { describe, expect, it } from "vite-plus/test";
import type { PendingDevice } from "./api";
import { describeAddress, formatCode, nextRequest } from "./device-requests";

const req = (id: string, requestedAt: number): PendingDevice => ({
  id,
  deviceName: id,
  address: "192.168.1.5",
  requestedAt,
  choices: [],
});

describe("formatCode", () => {
  it("splits a six-character code in half", () => {
    expect(formatCode("abc123")).toBe("ABC 123");
    expect(formatCode("ABC-123")).toBe("ABC 123");
    expect(formatCode("ABC")).toBe("ABC");
  });
});

describe("describeAddress", () => {
  it("names loopback addresses", () => {
    for (const a of ["127.0.0.1", "::1", "::ffff:127.0.0.1", "localhost"])
      expect(describeAddress(a)).toBe("the server's own computer");
  });
  it("passes other addresses through", () => {
    expect(describeAddress("192.168.1.20")).toBe("192.168.1.20");
  });
});

describe("nextRequest", () => {
  it("picks the oldest request that wasn't dismissed", () => {
    const list = [req("b", 20), req("a", 10), req("c", 30)];
    expect(nextRequest(list, new Set())?.id).toBe("a");
    expect(nextRequest(list, new Set(["a"]))?.id).toBe("b");
    expect(nextRequest(list, new Set(["a", "b", "c"]))).toBeUndefined();
    expect(nextRequest([], new Set())).toBeUndefined();
  });
});
