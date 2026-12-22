package br.com.nuvemcustomfields.cashback;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import br.com.nuvemcustomfields.cashback.CashbackPlatform.Kind;
import br.com.nuvemcustomfields.cashback.CashbackPlatform.Order;
import br.com.nuvemcustomfields.cashback.CashbackPlatform.Receipt;
import br.com.nuvemcustomfields.cashback.CashbackPlatform.Shop;
import br.com.nuvemcustomfields.cashback.CashbackPlatform.Signal;
import org.junit.jupiter.api.Test;

class CashbackPlatformTest {
    @Test
    void preservesOpaqueReferencesAndScopesThemByPlatformAppAndStore() {
        var shopify = new Shop(Kind.SHOPIFY, "cashback", "gid://shopify/Shop/991");
        var nuvemshop = new Shop(Kind.NUVEMSHOP, "cashback", "991");
        var otherApp = new Shop(Kind.SHOPIFY, "cashback-other", "gid://shopify/Shop/991");
        var otherPlatformSameStore = new Shop(Kind.NUVEMSHOP, "cashback", "gid://shopify/Shop/991");
        var order = new Order(shopify, "gid://shopify/Order/81");

        assertThat(order.shop()).isEqualTo(shopify);
        assertThat(order.externalId()).isEqualTo("gid://shopify/Order/81");
        assertThat(order).isNotEqualTo(new Order(nuvemshop, "gid://shopify/Order/81"));
        assertThat(order).isNotEqualTo(new Order(otherApp, "gid://shopify/Order/81"));
        assertThat(order).isNotEqualTo(new Order(otherPlatformSameStore, "gid://shopify/Order/81"));
        assertThat(order).isNotEqualTo(new Order(shopify, "gid://shopify/Order/82"));
        assertThat(new Order(nuvemshop, "81")).isNotEqualTo(new Order(nuvemshop, "081"));
    }

    @Test
    void bindsEveryReceiptToItsGenerationWithoutChangingTheSignal() {
        var order = new Order(new Shop(Kind.NUVEMSHOP, "721", "991"), "81");
        var signal = new Signal(order, "order/paid");
        var receipt = signal.inGeneration(7);

        assertThat(receipt.signal()).isSameAs(signal);
        assertThat(receipt.generation()).isEqualTo(7);
        assertThat(signal.inGeneration(8).generation()).isEqualTo(8);
        assertThat(signal.inGeneration(8)).isNotEqualTo(receipt);
        assertThat(receipt).isEqualTo(new Receipt(signal, 7));
    }

    @Test
    void rejectsMissingPlatformAndBlankReferences() {
        assertThatThrownBy(() -> new Shop(null, "cashback", "991"))
                .isInstanceOf(NullPointerException.class);
        assertThatThrownBy(() -> new Shop(Kind.SHOPIFY, " ", "991"))
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> new Shop(Kind.SHOPIFY, "cashback", "\t"))
                .isInstanceOf(IllegalArgumentException.class);
        var shop = new Shop(Kind.SHOPIFY, "cashback", "991");
        assertThatThrownBy(() -> new Order(null, "81"))
                .isInstanceOf(NullPointerException.class);
        assertThatThrownBy(() -> new Order(shop, " "))
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> new Signal(null, "order/paid"))
                .isInstanceOf(NullPointerException.class);
        assertThatThrownBy(() -> new Signal(new Order(shop, "81"), " "))
                .isInstanceOf(IllegalArgumentException.class);
    }
}
