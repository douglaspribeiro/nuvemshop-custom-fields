export type CheckoutContext = Readonly<{
  platform: "nuvemshop" | "shopify";
  appId: string;
  storeId: string;
  cartId: string;
  sessionId: string;
  currency: string;
}>;

export type CheckoutQuote = Readonly<{
  id: string;
  currency: string;
  availableMinor: string;
  applicableMinor: string;
  widgetColor?: string;
}>;

/**
 * The future provider verifies the buyer, current installation and cart server-side.
 * SDK context is correlation data. A quote references an authorized snapshot and expires.
 */
export interface CashbackCheckoutProvider {
  supportsCheckout(context: CheckoutContext): boolean;
  quote(context: CheckoutContext, signal: AbortSignal): Promise<CheckoutQuote | null>;
  // Revalidate the quote, cart revision, discounts and identity against the provider's current checkout.
  // Atomically replace the expected coupon and apply at most once, even if the client aborts.
  // "applied" requires confirmation of the quoted amount in checkout.
  apply(
    context: CheckoutContext,
    quoteId: string,
    expectedCoupon: string | null,
    signal: AbortSignal,
  ): Promise<"applied" | "changed">;
}
