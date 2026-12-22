import { LOCALES, balanceLines, texts, widgetButtonStyle } from "./presentation";

export function bindWidgetPreview(editor: HTMLElement) {
  const color = editor.querySelector<HTMLInputElement>("[data-cashback-color]");
  const button = editor.querySelector<HTMLButtonElement>("[data-cashback-preview-button]");
  const amounts = editor.querySelectorAll<HTMLElement>("[data-cashback-preview-amount]");
  if (!color || !button || amounts.length !== 3) return;

  const requestedCurrency = editor.dataset.currency;
  const currency = requestedCurrency && Object.prototype.hasOwnProperty.call(LOCALES, requestedCurrency)
    ? requestedCurrency : undefined;
  const locale = currency ? LOCALES[currency] : editor.dataset.locale === "es" ? "es" : "pt-BR";
  const digits = currency
    ? new Intl.NumberFormat(locale, { style: "currency", currency }).resolvedOptions().maximumFractionDigits ?? 0
    : 0;
  const unit = 10n ** BigInt(digits);
  const values = balanceLines(locale, { currency, available: 20n * unit, applicable: 12n * unit });
  amounts.forEach((line, index) => { line.textContent = values[index]; });
  button.textContent = texts(locale).use;
  const paint = () => Object.assign(button.style, widgetButtonStyle(color.value));
  color.addEventListener("input", paint);
  paint();
  editor.querySelector("[data-cashback-preview-generic]")?.toggleAttribute("hidden", Boolean(currency));
  editor.querySelector<HTMLElement>("[data-cashback-preview]")?.removeAttribute("hidden");
}

if (typeof document !== "undefined") {
  document.querySelectorAll<HTMLElement>("[data-cashback-editor]").forEach(bindWidgetPreview);
}
