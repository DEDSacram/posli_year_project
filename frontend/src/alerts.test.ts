// @vitest-environment jsdom
import { describe, expect, it } from "vitest";
import { summaryToAlerts } from "./alerts";
import type { ConversationSummary } from "./types";

function summary(over: Partial<ConversationSummary>): ConversationSummary {
  return {
    conversationId: 10,
    listingId: 7,
    listingTitle: "Kolo",
    otherUserId: 2,
    otherDisplayName: "Prodejce",
    lastMessage: { id: 100, conversationId: 10, senderId: 2, bodyText: "Ahoj", sentAt: "2026-12-01T00:00:00Z" },
    ...over,
  };
}

describe("summaryToAlerts", () => {
  it("nová zpráva od protistrany je alert s názvem a náhledem", () => {
    const alerts = summaryToAlerts([summary({})], {}, 1);
    expect(alerts).toHaveLength(1);
    expect(alerts[0]).toMatchObject({ kind: "chat", id: 10, title: "Prodejce", href: "/chat/10" });
    expect(alerts[0].subtitle).toContain("Kolo");
    expect(alerts[0].subtitle).toContain("Ahoj");
  });

  it("vlastní poslední zpráva alert nevytvoří", () => {
    const s = summary({ lastMessage: { id: 101, conversationId: 10, senderId: 1, bodyText: "já", sentAt: "" } });
    expect(summaryToAlerts([s], {}, 1)).toHaveLength(0);
  });

  it("již viděná zpráva (seen) alert nevytvoří", () => {
    expect(summaryToAlerts([summary({})], { "10": 100 }, 1)).toHaveLength(0);
    expect(summaryToAlerts([summary({})], { "10": 99 }, 1)).toHaveLength(1);
  });

  it("konverzace bez zpráv se přeskočí a chybějící jméno se nezobrazí jako interní ID", () => {
    const a = summary({ lastMessage: null });
    const b = summary({
      conversationId: 11, otherUserId: 8, otherDisplayName: null, listingTitle: null,
    });
    const alerts = summaryToAlerts([a, b], {}, 1);
    expect(alerts).toHaveLength(1);
    expect(alerts[0].title).toBe("Protistrana");
    expect(alerts[0].subtitle).toContain("Inzerát");
    expect(alerts[0].title).not.toContain("#8");
    expect(alerts[0].subtitle).not.toContain("#7");
  });
});
