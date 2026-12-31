import type { QuoteAmounts } from "./checkout";

/** Currency -> default region, only to format amounts. Language comes from the store. */
export const LOCALES: Readonly<Record<string, string>> = {
  BRL: "pt-BR", ARS: "es-AR", MXN: "es-MX", COP: "es-CO", CLP: "es-CL",
};

/**
 * Locale follows the store/checkout language (state.store.language), never
 * the currency: a Spanish store charging in BRL reads Spanish. The currency
 * only supplies the region for number formatting. Unknown language falls
 * back to the currency locale (legacy behavior).
 */
export function localeFor(language: string | null | undefined, currency: string): string {
  const region = LOCALES[currency]?.split("-")[1];
  if (language === "pt" || language === "es" || language === "en") {
    return region ? `${language}-${region}` : language;
  }
  return LOCALES[currency] ?? "pt-BR";
}

const pt = {
  loading: "Consultando seu cashback…",
  available: "Saldo disponível",
  applicable: "Você pode usar neste pedido",
  remainder: "Saldo após o pagamento se você usar o cashback",
  empty: "Você ainda não tem cashback disponível.",
  ineligible: "Neste pedido, o cashback não está disponível.",
  use: "Usar cashback",
  confirmation: "Para usar o cashback, confirme a substituição do cupom atual.",
  currentCoupon: "Cupom atual",
  cashbackValue: "Cashback neste pedido",
  replace: "Substituir cupom e usar cashback",
  keep: "Manter cupom atual",
  applying: "Aplicando cashback…",
  applied: "Cashback aplicado ao pedido.",
  remove: "Remover cashback",
  removing: "Removendo cashback…",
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
  currentCoupon: "Cupón actual",
  cashbackValue: "Cashback en este pedido",
  replace: "Reemplazar cupón y usar cashback",
  keep: "Mantener el cupón actual",
  applying: "Aplicando cashback…",
  applied: "Cashback aplicado al pedido.",
  remove: "Quitar cashback",
  removing: "Quitando cashback…",
  error: "No pudimos completar la consulta o aplicación. Puedes continuar con la compra.",
  retry: "Consultar cashback de nuevo",
};
const en: typeof pt = {
  loading: "Checking your cashback…",
  available: "Available balance",
  applicable: "You can use on this order",
  remainder: "Balance after payment if you use the cashback",
  empty: "You don't have cashback available yet.",
  ineligible: "Cashback is not available on this order.",
  use: "Use cashback",
  confirmation: "To use cashback, confirm replacing your current coupon.",
  currentCoupon: "Current coupon",
  cashbackValue: "Cashback on this order",
  replace: "Replace coupon and use cashback",
  keep: "Keep current coupon",
  applying: "Applying cashback…",
  applied: "Cashback applied to this order.",
  remove: "Remove cashback",
  removing: "Removing cashback…",
  error: "We couldn't finish checking or applying cashback. You can continue your purchase.",
  retry: "Check cashback again",
};

export function texts(locale: string) {
  if (locale.startsWith("es")) return es;
  if (locale.startsWith("en")) return en;
  return pt;
}

export function moneyText(minor: bigint, locale: string, currency?: string) {
  if (!currency) return new Intl.NumberFormat(locale).format(minor);
  const format = new Intl.NumberFormat(locale, { style: "currency", currency });
  const digits = format.resolvedOptions().maximumFractionDigits ?? 0;
  const scale = 10n ** BigInt(digits);
  const fraction = String(minor % scale).padStart(digits, "0");
  return format.formatToParts(minor / scale)
    .map(part => part.type === "fraction" ? fraction : part.value)
    .join("");
}

/**
 * Balance lines with zero amounts hidden: "use R$ 0,00" and "remaining
 * R$ 0,00" are noise (UI/UX review, cashback checkout item). The available
 * line is always shown when there is a balance; with no balance the widget
 * does not render at all.
 */
export function balanceLines(locale: string, amounts: Omit<QuoteAmounts, "currency"> & { currency?: string }) {
  const copy = texts(locale);
  const format = (value: bigint) => moneyText(value, locale, amounts.currency);
  const remainder = amounts.available - amounts.applicable;
  const lines = [`${copy.available} ${format(amounts.available)}`];
  if (amounts.applicable > 0n) lines.push(`${copy.applicable} ${format(amounts.applicable)}`);
  if (amounts.applicable > 0n && remainder > 0n) lines.push(`${copy.remainder} ${format(remainder)}`);
  return lines;
}

/**
 * Current coupon vs cashback, shown before the buyer confirms a swap so the
 * decision is never blind. The current-coupon line only appears when its
 * discount is actually known (a coupon with unknown/zero discount would
 * otherwise look worthless). Never includes any coupon code.
 */
export function comparisonLines(
  locale: string,
  currency: string,
  currentCouponDiscount: bigint | undefined,
  cashbackApplicable: bigint,
) {
  const copy = texts(locale);
  const lines: string[] = [];
  if (currentCouponDiscount !== undefined && currentCouponDiscount > 0n) {
    lines.push(`${copy.currentCoupon} −${moneyText(currentCouponDiscount, locale, currency)}`);
  }
  lines.push(`${copy.cashbackValue} −${moneyText(cashbackApplicable, locale, currency)}`);
  return lines;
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
