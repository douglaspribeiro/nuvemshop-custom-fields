// @vitest-environment jsdom
import { expect, it } from "vitest";
import { bindWidgetPreview } from "./preview";
import { balanceLines, texts, widgetButtonStyle } from "./presentation";

function renderPreview(locale: string, currency?: string) {
  document.body.innerHTML = `
    <section>
      <input type="color" value="#eeeeee" data-cashback-color>
      <div data-cashback-preview hidden>
        <p data-cashback-preview-generic hidden></p>
        <span data-cashback-preview-amount></span><span data-cashback-preview-amount></span>
        <span data-cashback-preview-amount></span><button data-cashback-preview-button></button>
      </div>
    </section>`;
  const editor = document.querySelector("section")!;
  editor.dataset.locale = locale;
  if (currency !== undefined) editor.dataset.currency = currency;
  bindWidgetPreview(editor);
  expect(editor.querySelector("[data-cashback-preview]")?.hasAttribute("hidden")).toBe(false);
  return editor;
}

it.each([["pt", "BRL", "pt-BR"], ["es", "MXN", "es-MX"]])(
  "uses the checkout amounts, label and contrasting colors for %s with %s", (language, currency, locale) => {
    const editor = renderPreview(language, currency);
    expect(editor.querySelector("[data-cashback-preview-generic]")?.hasAttribute("hidden")).toBe(true);
    expect([...editor.querySelectorAll("span")].map(element => element.textContent))
      .toEqual(balanceLines(locale, { currency, available: 2000n, applicable: 1200n }));
    const button = editor.querySelector("button")!;
    expect(button.textContent).toBe(texts(locale).use);
    expect(button.style.backgroundColor).toBe("rgb(238, 238, 238)");
    expect(button.style.color).toBe("rgb(0, 0, 0)");
    const input = editor.querySelector("input")!;
    input.value = "#111111";
    input.dispatchEvent(new Event("input"));
    expect(button.style.backgroundColor).toBe("rgb(17, 17, 17)");
    expect(button.style.color).toBe("rgb(255, 255, 255)");
    expect(widgetButtonStyle("url(evil)")).toEqual(widgetButtonStyle(undefined));
  },
);

it.each([
  ["pt", undefined, "Saldo disponível 20"],
  ["pt", "invalid", "Saldo disponível 20"],
  ["es", undefined, "Saldo disponible 20"],
  ["es", "invalid", "Saldo disponible 20"],
])("labels a generic %s preview when currency is %s", (language, currency, firstLine) => {
  const editor = renderPreview(language, currency);
  expect(editor.querySelector("[data-cashback-preview-generic]")?.hasAttribute("hidden")).toBe(false);
  expect(editor.querySelector("span")?.textContent).toBe(firstLine);
});
