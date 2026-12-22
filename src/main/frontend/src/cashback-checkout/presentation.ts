import type { QuoteAmounts } from "./checkout";

export const LOCALES: Readonly<Record<string, string>> = {
  BRL: "pt-BR", ARS: "es-AR", MXN: "es-MX", COP: "es-CO", CLP: "es-CL",
};

const pt = {
  loading: "Consultando seu cashback…",
  available: "Saldo disponível",
  applicable: "Você pode usar neste pedido",
  remainder: "Saldo após o pagamento se você usar o cashback",
  empty: "Você ainda não tem cashback disponível.",
  ineligible: "Neste pedido, o cashback não está disponível.",
  use: "Usar cashback",
  confirmation: "Para usar o cashback, confirme a substituição do cupom atual.",
  replace: "Substituir cupom e usar cashback",
  keep: "Manter cupom atual",
  applying: "Aplicando cashback…",
  applied: "Cashback aplicado ao pedido.",
  error: "Não foi possível concluir a consulta ou aplicação. Você pode continuar a compra.",
  retry: "Consultar cashback novamente",
};
const es: typeof pt = {
  loading: "Consultando tu cashback…",
  available: "Saldo disponible",
  applicable: "Puedes usar en este pedido",
  remainder: "Saldo después del pago si usas el cashback",
  empty: "Todavía no tienes cashback disponible.",
  ineligible: "El cashback no está disponible en este pedido.",
  use: "Usar cashback",
  confirmation: "Para usar el cashback, confirma el reemplazo del cupón actual.",
  replace: "Reemplazar cupón y usar cashback",
  keep: "Mantener el cupón actual",
  applying: "Aplicando cashback…",
  applied: "Cashback aplicado al pedido.",
  error: "No pudimos completar la consulta o aplicación. Puedes continuar con la compra.",
  retry: "Consultar cashback de nuevo",
};

export function texts(locale: string) {
  return locale.startsWith("es") ? es : pt;
}

function currencyText(minor: bigint, locale: string, currency: string) {
  const format = new Intl.NumberFormat(locale, { style: "currency", currency });
  const digits = format.resolvedOptions().maximumFractionDigits ?? 0;
  const scale = 10n ** BigInt(digits);
  const fraction = String(minor % scale).padStart(digits, "0");
  return format.formatToParts(minor / scale)
    .map(part => part.type === "fraction" ? fraction : part.value)
    .join("");
}

export function balanceLines(locale: string, amounts: Omit<QuoteAmounts, "currency"> & { currency?: string }) {
  const copy = texts(locale);
  const format = (value: bigint) => amounts.currency
    ? currencyText(value, locale, amounts.currency) : new Intl.NumberFormat(locale).format(value);
  return [
    `${copy.available} ${format(amounts.available)}`,
    `${copy.applicable} ${format(amounts.applicable)}`,
    `${copy.remainder} ${format(amounts.available - amounts.applicable)}`,
  ];
}

export function widgetButtonStyle(preference: unknown) {
  const backgroundColor = typeof preference === "string" && /^#[0-9a-f]{6}$/i.test(preference)
    ? preference : "#1B5E45";
  const channels = [1, 3, 5].map(index => {
    const srgb = Number.parseInt(backgroundColor.slice(index, index + 2), 16) / 255;
    return srgb <= 0.04045 ? srgb / 12.92 : ((srgb + 0.055) / 1.055) ** 2.4;
  });
  const luminance = 0.2126 * channels[0] + 0.7152 * channels[1] + 0.0722 * channels[2];
  return { backgroundColor, color: luminance > 0.179 ? "#000000" : "#FFFFFF" };
}
