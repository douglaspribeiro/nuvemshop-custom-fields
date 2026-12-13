package br.com.nuvemcustomfields.service;

import br.com.nuvemcustomfields.entity.Store;
import br.com.nuvemcustomfields.testsupport.ReleaseFlagFixture;
import org.junit.jupiter.api.Test;
import org.springframework.web.server.ResponseStatusException;
import static br.com.nuvemcustomfields.service.GlobalReleaseFlags.Flag.*;
import static org.assertj.core.api.Assertions.*;

class GlobalReleaseFlagsTest {
    @Test
    void missingRowsAreOffAndFlagsChangeIndependently() {
        var fixture = new ReleaseFlagFixture();
        var flags = fixture.flags();
        for (var flag : GlobalReleaseFlags.Flag.values()) {
            assertThat(flags.enabled(flag)).isFalse();
        }
        assertThatThrownBy(flags::requireProduction).isInstanceOf(ResponseStatusException.class);
        fixture.set(ULTRA_PRODUCTION, true);
        assertThatCode(flags::requireProduction).doesNotThrowAnyException();
        assertThat(flags.storefront()).isEqualTo(new GlobalReleaseFlags.Storefront(false, false, false, true));
        fixture.set(ULTRA_PRODUCTION, false);
        assertThatThrownBy(flags::requireProduction).isInstanceOf(ResponseStatusException.class);
    }

    @Test
    void pixControlsNewEnrollmentForBothActiveBrazilianStoresAndKeepsEligibility() {
        var fixture = new ReleaseFlagFixture();
        var first = store(1L, "BR");
        var second = store(2L, "br");
        var abroad = store(3L, "AR");
        for (boolean enabled : new boolean[]{true, false, true}) {
            fixture.set(SCHEDULED_PIX_ENROLLMENT, enabled);
            assertThat(fixture.flags().allowsScheduledPix(first)).isEqualTo(enabled);
            assertThat(fixture.flags().allowsScheduledPix(second)).isEqualTo(enabled);
            assertThat(fixture.flags().allowsScheduledPix(abroad)).isFalse();
        }
        second.setUninstalledAt(java.time.Instant.now());
        assertThat(fixture.flags().allowsScheduledPix(second)).isFalse();
    }

    @Test
    void uploadPolicyRestrictsNewFormatsWithoutChangingSavedConfiguration() {
        String saved = "JPG, PNG, PDF, HEIC, WebP, SVG";
        assertThat(BuyerUploadService.effectiveFormats(saved, false)).containsExactlyInAnyOrder("JPEG", "PNG", "PDF");
        assertThat(BuyerUploadService.effectiveFormats(saved, true)).containsExactlyInAnyOrder("JPEG", "PNG", "PDF", "HEIC", "WEBP", "SVG");
        assertThat(BuyerUploadService.effectiveFormats("SVG", false)).isEmpty();
        assertThat(BuyerUploadService.formatsForEditor("", false)).containsExactlyInAnyOrder("JPEG", "PNG", "PDF");
        assertThatThrownBy(() -> BuyerUploadService.formatsForEditor("WEBP", false)).hasMessage("upload.formats.disabled");
    }

    private Store store(long id, String country) {
        var store = new Store();
        store.setStoreId(id);
        store.setStoreCountryCode(country);
        return store;
    }
}
