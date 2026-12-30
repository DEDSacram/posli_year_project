import { describe, expect, it } from "vitest";
import { isAdminToken, rolesFromToken } from "./auth";

function token(payload: Record<string, unknown>): string {
  const b64 = (obj: unknown) =>
    btoa(JSON.stringify(obj)).replace(/=/g, "").replace(/\+/g, "-").replace(/\//g, "_");
  return `${b64({ alg: "none" })}.${b64(payload)}.sig`;
}

describe("rolesFromToken", () => {
  it("přečte role z access tokenu", () => {
    const t = token({ roles: ["SUPPORT", "COMPLIANCE"] });
    expect(rolesFromToken(t)).toEqual(["SUPPORT", "COMPLIANCE"]);
    expect(isAdminToken(t)).toBe(true);
  });

  it("běžný uživatel bez rolí není admin", () => {
    expect(rolesFromToken(token({ roles: [] }))).toEqual([]);
    expect(isAdminToken(token({ roles: [] }))).toBe(false);
    expect(rolesFromToken("nesmysl")).toEqual([]);
  });

  it("starý token s claim admin bez roles se nepočítá", () => {
    expect(isAdminToken(token({ admin: true }))).toBe(false);
  });
});
