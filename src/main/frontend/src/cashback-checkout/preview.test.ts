// @vitest-environment jsdom
import { expect, it } from "vitest";
import { bindWidgetPreview } from "./preview";
import { balanceLines, texts, widgetButtonStyle } from "./presentation";

it("previews the same amounts, label and live contrasting button colors as checkout", () => {
  document.body.innerHTML = `
    <section data-locale="es" data-currency="MXN">
      <input type="color" value="#eeeeee" data-cashback-color>
      <div data-cashback-preview hidden>
        <span data-cashback-preview-amount></span><span data-cashback-preview-amount></span>
        <span data-cashback-preview-amount></span><button data-cashback-preview-button></button>
      </div>
    </section>`;
  const editor = document.querySelector("section")!;
  bindWidgetPreview(editor);
  expect(editor.querySelector("[data-cashback-preview]")?.hasAttribute("hidden")).toBe(false);
  expect([...editor.querySelectorAll("span")].map(element => element.textContent))
    .toEqual(balanceLines("es-MX", { currency: "MXN", available: 2000n, applicable: 1200n }));
  const button = editor.querySelector("button")!;
  expect(button.textContent).toBe(texts("es-MX").use);
  expect(button.style.backgroundColor).toBe("rgb(238, 238, 238)");
  expect(button.style.color).toBe("rgb(0, 0, 0)");
  const input = editor.querySelector("input")!;
  input.value = "#111111";
  input.dispatchEvent(new Event("input"));
  expect(button.style.backgroundColor).toBe("rgb(17, 17, 17)");
  expect(button.style.color).toBe("rgb(255, 255, 255)");
  expect(widgetButtonStyle("url(evil)")).toEqual(widgetButtonStyle(undefined));
});
