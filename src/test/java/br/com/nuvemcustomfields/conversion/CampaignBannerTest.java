package br.com.nuvemcustomfields.conversion;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.time.Instant;
import java.time.ZoneId;
import org.junit.jupiter.api.Test;

class CampaignBannerTest {
    private static final ZoneId SHOP = ZoneId.of("America/Sao_Paulo");
    private static final CampaignCopy COPY = CampaignCopy.from("Faixa", "Mensagem", "#ffffff", "#000000");

    @Test
    void interpretsLocalDatesInTheStoreZoneAndUsesAnExclusiveEnd() {
        var banner = CampaignBanner.from("2030-01-01T09:00", "2030-01-01T10:30", "https://loja.example/regras",
                " Ver regras ", true, null, COPY, SHOP);
        assertThat(banner.startsAt()).isEqualTo(Instant.parse("2030-01-01T12:00:00Z"));
        assertThat(banner.endsAt()).isEqualTo(Instant.parse("2030-01-01T13:30:00Z"));
        assertThat(banner.linkLabel()).isEqualTo("Ver regras");
        assertThat(banner.activeAt(banner.startsAt())).isTrue();
        assertThat(banner.activeAt(banner.endsAt())).isFalse();
    }

    @Test
    void rejectsMissingReversedAndAmbiguousDates() {
        assertThatThrownBy(() -> CampaignBanner.from(null, "2030-01-01T10:30", null, null,
                false, null, COPY, SHOP)).hasMessage("conversion.error.banner.window");
        assertThatThrownBy(() -> CampaignBanner.from("2030-01-01T11:00", "2030-01-01T10:30", null, null,
                false, null, COPY, SHOP)).hasMessage("conversion.error.banner.window");
        var ny = ZoneId.of("America/New_York");
        assertThatThrownBy(() -> CampaignBanner.from("2030-11-03T01:30", "2030-11-03T10:30", null, null,
                false, null, COPY, ny)).hasMessage("conversion.error.banner.window");
        assertThatThrownBy(() -> CampaignBanner.from("2030-03-10T02:30", "2030-03-10T10:30", null, null,
                false, null, COPY, ny)).hasMessage("conversion.error.banner.window");
    }

    @Test
    void acceptsOnlyHttpsLinksWithAHostAndRequiresAnAccessibleLabel() {
        for (var invalid : new String[]{"javascript:alert(1)", "//example.com", "https://", "https://user@example.com"}) {
            assertThat(CampaignBanner.validLink(invalid)).isFalse();
        }
        assertThatThrownBy(() -> CampaignBanner.from("2030-01-01T09:00", "2030-01-01T10:30", "https://example.com",
                null, false, null, COPY, SHOP)).hasMessage("conversion.error.banner.link");
    }

    @Test
    void requiresConditionForExplicitFreeShippingInPortugueseAndSpanish() {
        for (var message : new String[]{"Frete grátis", "Frete sem custo", "Frete sem cobrança",
                "Envío gratuito", "Envío sin costo", "Envío sin coste"}) {
            var copy = CampaignCopy.from("Campanha", message, "#ffffff", "#000000");
            assertThatThrownBy(() -> CampaignBanner.from("2030-01-01T09:00", "2030-01-01T10:30", null, null,
                    false, " ", copy, SHOP)).hasMessage("conversion.error.banner.shipping");
            assertThat(CampaignBanner.from("2030-01-01T09:00", "2030-01-01T10:30", null, null,
                    false, " Somente para retirada ", copy, SHOP).shippingCondition()).isEqualTo("Somente para retirada");
        }
    }
}
