export type CheckoutContext = Readonly<{
  platform: "nuvemshop" | "shopify";
  appId: string;
  storeId: string;
  cartId: string;
  sessionId: string;
  currency: string;
  /**
   * Buyer identity as typed/logged in the checkout (state.customer). This is
   * correlation data from the browser, never proof: the backend must match it
   * against the balance owner and revalidate on every call. Absent e-mail
   * means the widget must not even ask for a quote (fail-closed, no probing).
   */
  email?: string | null;
  customerId?: string | null;
  /** Store/checkout language locale (e.g. "pt-BR", "es-MX"), not currency-derived. */
  locale?: string;
  /** Coupon currently in the cart (the buyer's own, visible in checkout). */
  currentCouponCode?: string | null;
  /** Discount of the coupon currently in the cart, minor units, when known. */
  currentCouponDiscountMinor?: string | null;
  /** Cart merchandise subtotal, minor units, when known. */
  cartSubtotalMinor?: string | null;
  /** Eligible base for cashback (subtotal minus non-coupon discounts), minor units. */
  eligibleBaseMinor?: string | null;
}>;

export type CheckoutQuote = Readonly<{
  id: string;
  currency: string;
  availableMinor: string;
  applicableMinor: string;
  widgetColor?: string;
  expiresAt?: string;
}>;

/**
 * Applies/removes the cashback coupon in the platform checkout. The coupon
 * code crosses this boundary only: it is never rendered, logged or stored in
 * presentation state. Resolves true only on the platform success event
 * (coupon:add:success / coupon:remove:success), false on fail/timeout/abort.
 */
export interface CouponGateway {
  addCoupon(code: string, signal: AbortSignal): Promise<boolean>;
  removeCoupon(signal: AbortSignal): Promise<boolean>;
}

/**
 * The provider verifies the buyer, current installation and cart server-side.
 * SDK context is correlation data. A quote references an authorized snapshot and expires.
 */
export interface CashbackCheckoutProvider {
  supportsCheckout(context: CheckoutContext): boolean;
  // Map a server-side debt block / no balance / unauthorized to null without exposing amounts.
  quote(context: CheckoutContext, signal: AbortSignal): Promise<CheckoutQuote | null>;
  // Revalidate the quote, cart revision, discounts and identity against the provider's current checkout.
  // Reserve server-side, apply the single-use coupon via the platform, and confirm.
  // If new debt blocks a previously quoted amount, return "changed" without altering the coupon.
  // "applied" requires confirmation of the quoted amount in checkout.
  apply(
    context: CheckoutContext,
    quoteId: string,
    expectedCoupon: string | null,
    signal: AbortSignal,
  ): Promise<"applied" | "changed">;
  // Buyer asked to remove the applied cashback: take the coupon out of the
  // cart first, then release the reservation server-side. Idempotent.
  remove(context: CheckoutContext, signal: AbortSignal): Promise<void>;
  // The applied coupon disappeared or was swapped outside our control
  // (coupon:removed / another coupon applied). Fire-and-forget release of the
  // reservation; must never throw into the checkout.
  notifyCouponRemoved?(context: CheckoutContext): void;
}
