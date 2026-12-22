package br.com.nuvemcustomfields.cashback;

import br.com.nuvemcustomfields.cashback.CashbackCalculation.Amounts;
import br.com.nuvemcustomfields.cashback.CashbackCalculation.Redemption;
import com.fasterxml.jackson.annotation.JsonIgnoreProperties;
import com.fasterxml.jackson.annotation.JsonProperty;
import java.math.BigDecimal;
import java.util.Currency;
import java.util.List;

final class CashbackPaidOrder {
    private CashbackPaidOrder() {}

    sealed interface Evidence permits Merchandise, Review {}

    record Merchandise(long customerId, Amounts amounts) implements Evidence {}

    enum Review implements Evidence {
        CREDIT_CUSTOMER_SCOPE_MISSING, CREDIT_CUSTOMER_UNVERIFIED, CREDIT_DISCOUNT_UNATTRIBUTED,
        CREDIT_AMOUNTS_UNRECONCILED,
        CREDIT_CURRENCY_MISMATCH
    }

    @JsonIgnoreProperties(ignoreUnknown = true)
    record Item(String price, String quantity) {}

    @JsonIgnoreProperties(ignoreUnknown = true)
    record Promotion(@JsonProperty("total_discount_amount") String total, List<Object> contents,
            @JsonProperty("promotions_applied") List<Object> applied) {}

    static Evidence evidence(String customerId, String currencyCode, List<Item> products,
            String subtotal, String total, String paidTotal, String paidWithFees, String shipping,
            String discount, String gatewayDiscount, String couponDiscount, String couponId,
            List<Object> coupon, Promotion promotion) {
        long buyer;
        try {
            buyer = Long.parseLong(customerId);
        } catch (NumberFormatException ex) {
            return Review.CREDIT_CUSTOMER_UNVERIFIED;
        }
        if (buyer <= 0) {
            return Review.CREDIT_CUSTOMER_UNVERIFIED;
        }
        try {
            if (couponId != null || !emptyArray(coupon) || decimal(couponDiscount).signum() != 0
                    || !noPromotion(promotion)) {
                return Review.CREDIT_DISCOUNT_UNATTRIBUTED;
            }
            BigDecimal productsBeforeDiscount = itemTotal(products);
            BigDecimal orderDiscount = decimal(discount);
            if (productsBeforeDiscount.compareTo(decimal(subtotal)) != 0
                    || orderDiscount.compareTo(decimal(gatewayDiscount)) != 0) {
                return Review.CREDIT_AMOUNTS_UNRECONCILED;
            }

            var currency = Currency.getInstance(currencyCode == null ? "" : currencyCode);
            var paid = CashbackCalculation.money(decimal(paidTotal), currency);
            if (paid.compareTo(decimal(total)) != 0) {
                return Review.CREDIT_AMOUNTS_UNRECONCILED;
            }
            var charged = paidWithFees == null ? paid : CashbackCalculation.money(decimal(paidWithFees), currency);
            if (charged.compareTo(paid) < 0) {
                return Review.CREDIT_AMOUNTS_UNRECONCILED;
            }
            var freight = CashbackCalculation.money(decimal(shipping), currency);
            BigDecimal extra = paid.subtract(productsBeforeDiscount.subtract(orderDiscount)).subtract(freight);
            if (extra.signum() < 0) {
                return Review.CREDIT_AMOUNTS_UNRECONCILED;
            }
            // The balance above merchandise and shipping includes any separately reported fees.
            var amounts = new Amounts(currency, productsBeforeDiscount, orderDiscount, freight,
                    extra.add(charged.subtract(paid)), Redemption.NONE_CONFIRMED);
            return new Merchandise(buyer, amounts);
        } catch (IllegalArgumentException | ArithmeticException ex) {
            return Review.CREDIT_AMOUNTS_UNRECONCILED;
        }
    }

    private static BigDecimal itemTotal(List<Item> items) {
        if (items == null || items.isEmpty()) {
            throw new IllegalArgumentException("Pedido sem produtos");
        }
        var total = BigDecimal.ZERO;
        for (Item item : items) {
            int quantity = item == null ? 0 : Integer.parseInt(item.quantity());
            if (quantity <= 0) {
                throw new IllegalArgumentException("Quantidade de produto inválida");
            }
            total = total.add(decimal(item.price()).multiply(BigDecimal.valueOf(quantity)));
        }
        return total;
    }

    private static boolean noPromotion(Promotion promotion) {
        return promotion != null && decimal(promotion.total()).signum() == 0
                && emptyArray(promotion.contents()) && emptyArray(promotion.applied());
    }

    private static boolean emptyArray(List<?> value) {
        return value != null && value.isEmpty();
    }

    private static BigDecimal decimal(String value) {
        if (value == null || !value.matches("[0-9]{1,15}(\\.[0-9]{1,8})?")) {
            throw new IllegalArgumentException("Valor monetário ausente ou inválido");
        }
        return new BigDecimal(value);
    }
}
