// @vitest-environment jsdom
import { useState } from "react";
import { cleanup, fireEvent, render, screen } from "@testing-library/react";
import { afterEach, describe, expect, it } from "vitest";
import DateField from "./DateField";
import { vDob } from "./validation";

afterEach(() => cleanup());

function Harness({ initial = "" }: { initial?: string }) {
  const [value, setValue] = useState(initial);
  return (
    <DateField
      label="Datum narození"
      required
      value={value}
      onChange={setValue}
      validate={vDob}
      hint="Zadejte jako DD.MM.RRRR."
    />
  );
}

const input = () => screen.getByLabelText(/Datum narození/) as HTMLInputElement;

describe("DateField", () => {
  it("při psaní doplní tečky do českého formátu", () => {
    render(<Harness />);
    fireEvent.change(input(), { target: { value: "05051990" } });
    expect(input().value).toBe("05.05.1990");
  });

  it("po opuštění doplní úvodní nuly", () => {
    render(<Harness />);
    fireEvent.change(input(), { target: { value: "5.5.1990" } });
    fireEvent.blur(input());
    expect(input().value).toBe("05.05.1990");
  });

  it("zobrazí chybu po blur u prázdného a neúplného data", () => {
    render(<Harness />);
    fireEvent.blur(input());
    expect(screen.getByRole("alert").textContent).toMatch(/povinné/i);

    fireEvent.change(input(), { target: { value: "12345" } });
    fireEvent.blur(input());
    expect(screen.getByRole("alert").textContent).toMatch(/DD\.MM\.RRRR/);

    fireEvent.change(input(), { target: { value: "31021990" } });
    fireEvent.blur(input());
    expect(screen.getByRole("alert").textContent).toMatch(/Neplatné datum/);
  });

  it("kalendář vyplní vybraný den a zavře se", () => {
    render(<Harness initial="15.05.1990" />);
    fireEvent.click(screen.getByRole("button", { name: "Vybrat datum z kalendáře" }));
    expect(screen.getByRole("dialog", { name: "Kalendář" })).toBeTruthy();

    fireEvent.click(screen.getByRole("button", { name: "20. 5. 1990" }));
    expect(input().value).toBe("20.05.1990");
    expect(screen.queryByRole("dialog")).toBeNull();
  });

  it("Escape kalendář zavře", () => {
    render(<Harness initial="15.05.1990" />);
    fireEvent.click(screen.getByRole("button", { name: "Vybrat datum z kalendáře" }));
    expect(screen.getByRole("dialog")).toBeTruthy();
    fireEvent.keyDown(document, { key: "Escape" });
    expect(screen.queryByRole("dialog")).toBeNull();
  });
});
