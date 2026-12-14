package br.com.nuvemcustomfields.properties;

import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;

class FeatureAccessPropertiesTest {
    @Test void grantsOnlyTheConfiguredFeatureToTheConfiguredStore() {
        var access = new FeatureAccessProperties("42:apps-menu, 99:product-complements");

        assertThat(access.allows(42L, FeatureAccessProperties.Feature.APPS_MENU)).isTrue();
        assertThat(access.allows(42L, FeatureAccessProperties.Feature.PRODUCT_COMPLEMENTS)).isFalse();
        assertThat(access.allows(99L, FeatureAccessProperties.Feature.APPS_MENU)).isFalse();
        assertThat(access.allows(142L, FeatureAccessProperties.Feature.APPS_MENU)).isFalse();
    }

    @Test void merchantInterfaceGrantIsIndependentOfComplementAccess() {
        var access = new FeatureAccessProperties("42:merchant-interface-preview, 99:product-complements");

        assertThat(access.allows(42L, FeatureAccessProperties.Feature.MERCHANT_INTERFACE_PREVIEW)).isTrue();
        assertThat(access.allows(42L, FeatureAccessProperties.Feature.PRODUCT_COMPLEMENTS)).isFalse();
        assertThat(access.allows(99L, FeatureAccessProperties.Feature.MERCHANT_INTERFACE_PREVIEW)).isFalse();
    }

    @Test void malformedConfigurationOrFeatureNeverGrantsAccess() {
        for (String value : new String[]{null, "", "42:apps-menu,invalid", "42:Apps-menu", "42:apps-menu,"}) {
            assertThat(new FeatureAccessProperties(value).allows(42L, FeatureAccessProperties.Feature.APPS_MENU)).isFalse();
        }
        assertThat(new FeatureAccessProperties("42:apps-menu").allows(42L, FeatureAccessProperties.Feature.PRODUCT_COMPLEMENTS)).isFalse();
    }

    @Test void scheduledPixGlobalBrDefaultsToFalseAndOnlyAllowsAllowlist() {
        var access = new FeatureAccessProperties("42:scheduled-pix");
        assertThat(access.scheduledPixGlobalBr()).isFalse();
        assertThat(access.allowsScheduledPix(42L, "BR")).isTrue();
        assertThat(access.allowsScheduledPix(42L, "AR")).isFalse();
        assertThat(access.allowsScheduledPix(99L, "BR")).isFalse();
        assertThat(access.allowsScheduledPix(99L, "AR")).isFalse();
    }

    @Test void scheduledPixGlobalBrAllowsAnyBrazilStoreAndBlocksLatAmStores() {
        var access = new FeatureAccessProperties("42:scheduled-pix", true);
        assertThat(access.allowsScheduledPix(42L, " BR ")).isTrue();
        assertThat(access.allowsScheduledPix(99L, "BR")).isTrue();
        assertThat(access.allowsScheduledPix(99L, "br")).isTrue();
        for (String country : new String[]{"AR", "MX", "CL", "CO", "", " ", null}) {
            assertThat(access.allowsScheduledPix(99L, country)).isFalse();
            assertThat(access.allowsScheduledPix(42L, country)).isFalse();
            assertThat(new FeatureAccessProperties("42:scheduled-pix").allowsScheduledPix(42L, country)).isFalse();
        }
        assertThat(access.allowsScheduledPix(0L, "BR")).isFalse();
        assertThat(access.allowsScheduledPix(null, "BR")).isFalse();
    }
}
