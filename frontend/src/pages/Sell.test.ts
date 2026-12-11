// @vitest-environment jsdom
import { describe, expect, it } from "vitest";
import { draftKeyForUser } from "./Sell";

describe("draftKeyForUser", () => {
  it("je per-uživatelský (koncepty netečou mezi účty na sdíleném prohlížeči)", () => {
    expect(draftKeyForUser(1)).toBe("bazar-sell-draft:1");
    expect(draftKeyForUser(2)).toBe("bazar-sell-draft:2");
    expect(draftKeyForUser(1)).not.toBe(draftKeyForUser(2));
  });

  it("host bez účtu má vlastní klíč", () => {
    expect(draftKeyForUser(null)).toBe("bazar-sell-draft:guest");
    expect(draftKeyForUser(undefined)).toBe("bazar-sell-draft:guest");
  });
});
