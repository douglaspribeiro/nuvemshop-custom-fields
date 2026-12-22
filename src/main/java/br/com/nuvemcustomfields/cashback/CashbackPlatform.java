package br.com.nuvemcustomfields.cashback;

import java.util.Objects;

final class CashbackPlatform {
    private CashbackPlatform() {}

    enum Kind { NUVEMSHOP, SHOPIFY }

    record Shop(Kind platform, String appId, String externalId) {
        Shop {
            Objects.requireNonNull(platform);
            requireReference(appId);
            requireReference(externalId);
        }
    }

    record Order(Shop shop, String externalId) {
        Order {
            Objects.requireNonNull(shop);
            requireReference(externalId);
        }
    }

    record Signal(Order order, String topic) {
        Signal {
            Objects.requireNonNull(order);
            requireReference(topic);
        }

        Receipt inGeneration(long generation) {
            return new Receipt(this, generation);
        }
    }

    record Receipt(Signal signal, long generation) {}

    private static void requireReference(String reference) {
        if (reference == null || reference.isBlank()) {
            throw new IllegalArgumentException("Referência de plataforma ausente");
        }
    }
}
