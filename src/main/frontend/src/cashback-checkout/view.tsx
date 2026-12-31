import { Box, Button, Text, Toast } from "@tiendanube/nube-sdk-jsx";
import type { NubeComponent } from "@tiendanube/nube-sdk-types";
import type { CheckoutPresentation } from "./checkout";

import { balanceLines, comparisonLines, texts, widgetButtonStyle } from "./presentation";

export function CashbackCheckoutView({
  view, locale, amounts, widgetColor, currentCouponDiscount, onUse, onKeep, onRemove, onRetry,
}: CheckoutPresentation) {
  const copy = texts(locale);
  const canUse = amounts !== undefined && amounts.applicable > 0n;
  const components: NubeComponent[] = [<Text key="cashback-title" heading={3}>Cashback</Text>];
  if (amounts && view !== "loading") {
    // Zero lines are hidden inside balanceLines; no balance renders nothing
    // at all (the state machine clears the slot before this view).
    components.push(
      <Box key="cashback-amounts" direction="col" gap="4px">
        {balanceLines(locale, amounts).map((line, index) => (
          <Text key={`cashback-amount-${index}`}>{line}</Text>
        ))}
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
        <Button key="cashback-retry" variant="secondary" width="100%" style={{ minHeight: "44px" }} onClick={onRetry}>{copy.retry}</Button>,
      );
      break;
    case "ready":
      if (!canUse) {
        components.push(<Text key="cashback-empty">{copy.ineligible}</Text>);
      }
      break;
    case "confirm":
      components.push(<Text key="cashback-confirm">{copy.confirmation}</Text>);
      if (amounts) {
        // Current coupon x cashback, values only — never a coupon code.
        components.push(
          <Box key="cashback-comparison" direction="col" gap="4px">
            {comparisonLines(locale, amounts.currency, currentCouponDiscount, amounts.applicable)
              .map((line, index) => <Text key={`cashback-compare-${index}`}>{line}</Text>)}
          </Box>,
        );
      }
      components.push(
        <Button key="cashback-keep" variant="secondary" width="100%" style={{ minHeight: "44px" }} onClick={onKeep}>{copy.keep}</Button>,
      );
      break;
    case "applied":
      components.push(
        <Text key="cashback-applied">{copy.applied}</Text>,
        <Button key="cashback-remove" variant="secondary" width="100%" style={{ minHeight: "44px" }} onClick={onRemove}>{copy.remove}</Button>,
      );
      break;
    case "removing":
      components.push(
        <Button key="cashback-removing" variant="secondary" width="100%" style={{ minHeight: "44px" }} disabled onClick={onRemove}>{copy.removing}</Button>,
      );
      break;
  }
  if (canUse && (view === "ready" || view === "confirm" || view === "applying")) {
    components.push(
      <Button key="cashback-use" variant="primary" width="100%" style={{ ...widgetButtonStyle(widgetColor), minHeight: "44px" }} disabled={view === "applying"} onClick={onUse}>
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
