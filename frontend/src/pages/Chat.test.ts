// @vitest-environment jsdom
import { describe, expect, it } from "vitest";
import { quickRepliesFor } from "./Chat";

describe("rychlé odpovědi v chatu", () => {
  it("kupující se ptá na dostupnost a slevu, prodejce dostane odpovědi", () => {
    expect(quickRepliesFor(true)).toContain("Je to ještě dostupné?");
    expect(quickRepliesFor(true)).toContain("Šla by sleva?");
    expect(quickRepliesFor(false)).toContain("Ano, je stále k dispozici.");
    expect(quickRepliesFor(false)).not.toContain("Je to ještě dostupné?");
    expect(quickRepliesFor(false)).not.toContain("Šla by sleva?");
  });
});
