package br.com.nuvemcustomfields.conversion;

import static org.assertj.core.api.Assertions.*;

import java.time.Instant;
import java.util.Set;
import org.junit.jupiter.api.Test;

class ConversionCampaignTest {
    private final CampaignCopy first = CampaignCopy.from("Primeiro", "Texto inicial", "#F9EFE3", "#372219");
    private final CampaignCopy second = CampaignCopy.from("Segundo", "Texto revisado", "#FFFFFF", "#111111");
    private final Instant time = Instant.parse("2026-12-15T20:00:00Z");

    @Test
    void startsDisabledAndOnlyCopiesDraftWhenPublished() {
        var campaign = new ConversionCampaign("installation", first, Set.of(42L));
        assertThat(campaign.enabled()).isFalse();
        assertThat(campaign.published()).isNull();
        assertThat(campaign.publishedAt()).isNull();

        campaign.publish(1, time);
        campaign.edit(1, second, Set.of(43L));

        assertThat(campaign.enabled()).isTrue();
        assertThat(campaign.pendingChanges()).isTrue();
        assertThat(campaign.published()).isEqualTo(first);
        assertThat(campaign.publishedAt()).isEqualTo(time);
        assertThat(campaign.draft()).isEqualTo(second);
        assertThat(campaign.draftProducts()).containsExactly(43L);

        campaign.publish(2, time.plusSeconds(60));
        assertThat(campaign.published()).isEqualTo(second);
        assertThat(campaign.pendingChanges()).isFalse();
    }

    @Test
    void audienceOnlyEditsStayPendingUntilPublishedAndRepeatedChangesAreIdempotent() {
        var campaign = new ConversionCampaign("installation", first, Set.of(42L));
        campaign.publish(1, time);
        campaign.publish(1, time.plusSeconds(1));
        assertThat(campaign.publishedAt()).isEqualTo(time);

        campaign.edit(1, first, Set.of(43L));
        assertThat(campaign.pendingChanges()).isTrue();
        campaign.edit(2, first, Set.of(43L));
        assertThat(campaign.draftRevision()).isEqualTo(2);

        campaign.pause();
        campaign.pause();
        assertThat(campaign.enabled()).isFalse();
        assertThat(campaign.published()).isEqualTo(first);
        assertThat(campaign.publishedAt()).isEqualTo(time);

        campaign.publish(2, time.plusSeconds(2));
        assertThat(campaign.enabled()).isTrue();
        assertThat(campaign.pendingChanges()).isFalse();
        assertThat(campaign.publishedAt()).isEqualTo(time.plusSeconds(2));
    }

    @Test
    void staleTabsCannotOverwriteOrPublishUnseenChanges() {
        var campaign = new ConversionCampaign("installation", first, Set.of(42L));
        campaign.edit(1, second, Set.of(43L));

        assertThatThrownBy(() -> campaign.edit(1, first, Set.of(42L)))
                .hasMessage("conversion.error.stale");
        assertThatThrownBy(() -> campaign.publish(1, time)).hasMessage("conversion.error.stale");
        assertThat(campaign.enabled()).isFalse();
        assertThat(campaign.draft()).isEqualTo(second);
    }

    @Test
    void requiresTextSafeColorsAndReadableContrast() {
        assertThat(first.background()).isEqualTo("#f9efe3");
        assertThatThrownBy(() -> CampaignCopy.from(" ", "Texto", "#FFFFFF", "#000000"))
                .hasMessage("conversion.error.title");
        assertThatThrownBy(() -> CampaignCopy.from("Título", "x".repeat(241), "#FFFFFF", "#000000"))
                .hasMessage("conversion.error.message");
        assertThatThrownBy(() -> CampaignCopy.from("Título", "Texto", "#fff;display:none", "#000000"))
                .hasMessage("conversion.error.color");
        assertThatThrownBy(() -> CampaignCopy.from("Título", "Texto", "#FFFFFF", "#EEEEEE"))
                .hasMessage("conversion.error.contrast");
    }
}
