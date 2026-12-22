import { LOCALES, balanceLines, texts, widgetButtonStyle } from "./presentation";

export function bindWidgetPreview(editor: HTMLElement) {
  const color = editor.querySelector<HTMLInputElement>("[data-cashback-color]");
  const button = editor.querySelector<HTMLButtonElement>("[data-cashback-preview-button]");
  const amounts = editor.querySelectorAll<HTMLElement>("[data-cashback-preview-amount]");
  const fallbackCurrency = editor.dataset.locale === "es" ? "ARS" : "BRL";
  const requestedCurrency = editor.dataset.currency;
  const currency = requestedCurrency && Object.prototype.hasOwnProperty.call(LOCALES, requestedCurrency)
    ? requestedCurrency : fallbackCurrency;
  const locale = LOCALES[currency];
  if (!color || !button || amounts.length !== 3) return;
  const digits = new Intl.NumberFormat(locale, { style: "currency", currency }).resolvedOptions().maximumFractionDigits ?? 0;
  const unit = 10n ** BigInt(digits);
  const values = balanceLines(locale, { currency, available: 20n * unit, applicable: 12n * unit });
  amounts.forEach((line, index) => { line.textContent = values[index]; });
  button.textContent = texts(locale).use;
  const paint = () => Object.assign(button.style, widgetButtonStyle(color.value));
  color.addEventListener("input", paint);
  paint();
  editor.querySelector<HTMLElement>("[data-cashback-preview]")?.removeAttribute("hidden");
}

if (typeof document !== "undefined") {
  document.querySelectorAll<HTMLElement>("[data-cashback-editor]").forEach(bindWidgetPreview);
}
