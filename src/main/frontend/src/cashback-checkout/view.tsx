import { Box, Button, Text, Toast } from "@tiendanube/nube-sdk-jsx";
import type { NubeComponent } from "@tiendanube/nube-sdk-types";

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

export type CheckoutView = "loading" | "ready" | "confirm" | "applying" | "applied" | "error";
export type QuoteAmounts = { currency: string; available: bigint; applicable: bigint };

function texts(locale: string) {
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

export function CashbackCheckoutView({ view, locale, amounts, onUse, onKeep, onRetry }: {
  view: CheckoutView;
  locale: string;
  amounts?: QuoteAmounts;
  onUse: () => void;
  onKeep: () => void;
  onRetry: () => void;
}) {
  const copy = texts(locale);
  const canUse = amounts !== undefined && amounts.applicable > 0n;
  const components: NubeComponent[] = [<Text key="cashback-title" heading={3}>Cashback</Text>];
  if (amounts) {
    const format = (minor: bigint) => currencyText(minor, locale, amounts.currency);
    components.push(
      <Box key="cashback-amounts" direction="col" gap="4px">
        <Text key="cashback-balance">{`${copy.available} ${format(amounts.available)}`}</Text>
        <Text key="cashback-applicable">{`${copy.applicable} ${format(amounts.applicable)}`}</Text>
        <Text key="cashback-remainder">{`${copy.remainder} ${format(amounts.available - amounts.applicable)}`}</Text>
      </Box>,
    );
  }
  switch (view) {
    case "loading":
      components.push(<Text key="cashback-loading">{copy.loading}</Text>);
      break;
    case "error":
      components.push(
        <Text key="cashback-error">{copy.error}</Text>,
        <Button key="cashback-retry" variant="secondary" width="100%" onClick={onRetry}>{copy.retry}</Button>,
      );
      break;
    case "ready":
      if (!canUse) {
        components.push(<Text key="cashback-empty">{amounts?.available === 0n ? copy.empty : copy.ineligible}</Text>);
      }
      break;
    case "confirm":
      components.push(
        <Text key="cashback-confirm">{copy.confirmation}</Text>,
        <Button key="cashback-keep" variant="secondary" width="100%" onClick={onKeep}>{copy.keep}</Button>,
      );
      break;
    case "applied":
      components.push(<Text key="cashback-applied">{copy.applied}</Text>);
      break;
  }
  if (canUse && (view === "ready" || view === "confirm" || view === "applying")) {
    components.push(
      <Button key="cashback-use" variant="primary" width="100%" disabled={view === "applying"} onClick={onUse}>
        {view === "confirm" ? copy.replace : view === "applying" ? copy.applying : copy.use}
      </Button>,
    );
  }
  return (
    <Box key="cashback-checkout" direction="col" gap="8px" padding="12px" width="100%">
      {components}
    </Box>
  );
}

export function CashbackCheckoutNotice({ view, locale }: { view: "applied" | "error"; locale: string }) {
  const copy = texts(locale);
  return (
    <Toast.Root key={`cashback-notice-${view}`} variant={view === "applied" ? "success" : "error"}>
      <Toast.Title>{view === "applied" ? copy.applied : copy.error}</Toast.Title>
    </Toast.Root>
  );
}
