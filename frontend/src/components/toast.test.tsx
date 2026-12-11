// @vitest-environment jsdom
import { cleanup, render, screen, waitFor } from "@testing-library/react";
import { afterEach, describe, expect, it } from "vitest";
import { ToastHost, toast, toastError } from "./toast";

afterEach(() => cleanup());

describe("ToastHost", () => {
  it("zobrazí error toast s rolí alert", async () => {
    render(<ToastHost />);
    toast("Něco se pokazilo", "error");
    expect((await screen.findByRole("alert")).textContent).toContain("Něco se pokazilo");
  });

  it("toastError vytáhne hlášku z Error objektu", async () => {
    render(<ToastHost />);
    toastError(new Error("detail chyby"));
    await waitFor(() => expect(screen.getByRole("alert").textContent).toContain("detail chyby"));
  });
});
