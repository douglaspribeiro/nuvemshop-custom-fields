package br.com.nuvemcustomfields.controller;

import br.com.nuvemcustomfields.dto.FieldForm;
import br.com.nuvemcustomfields.entity.FieldType;
import br.com.nuvemcustomfields.entity.PersonalizationRule;
import br.com.nuvemcustomfields.entity.PlanType;
import br.com.nuvemcustomfields.entity.Store;
import br.com.nuvemcustomfields.i18n.Messages;
import br.com.nuvemcustomfields.service.AdminStoreService;
import br.com.nuvemcustomfields.service.BuyerUploadService;
import br.com.nuvemcustomfields.service.NuvemshopApiClient;
import br.com.nuvemcustomfields.service.PersonalizationAdminService;
import br.com.nuvemcustomfields.service.PlanLimitService;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.springframework.context.i18n.LocaleContextHolder;
import org.springframework.context.support.ResourceBundleMessageSource;
import org.springframework.mock.web.MockHttpSession;
import org.springframework.ui.ExtendedModelMap;
import org.springframework.validation.BeanPropertyBindingResult;
import org.springframework.web.servlet.mvc.support.RedirectAttributesModelMap;

import java.util.Locale;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

class AdminUploadFormatsTest {

    @ParameterizedTest
    @CsvSource(value = {
            "es-AR|Ingresá un formato por línea: JPEG, PNG, PDF, HEIC, WebP o SVG.",
            "pt-BR|Informe um formato por linha: JPEG, PNG, PDF, HEIC, WebP ou SVG."
    }, delimiter = '|')
    void rejectsAnUnsupportedUploadFormatWithLocalizedEditorGuidance(String languageTag, String expected) {
        var store = new Store();
        store.setStoreId(42L);
        store.setPlan(PlanType.PREMIUM_PLUS);
        store.setManualPlanOverride(true);

        var session = new MockHttpSession();
        var stores = mock(AdminStoreService.class);
        when(stores.requireCurrentStore(session)).thenReturn(store);

        var fields = mock(PersonalizationAdminService.class);
        var rule = new PersonalizationRule();
        when(fields.requireRuleWithFields(42L, 123L)).thenReturn(rule);

        var limits = mock(PlanLimitService.class);
        when(limits.canAddField(store, rule.getId())).thenReturn(true);

        var form = new FieldForm();
        form.setLabel("Archivo");
        form.setFieldType(FieldType.FILE_UPLOAD);
        form.setOptionsText("JPEG\nGIF");
        doAnswer(call -> {
            BuyerUploadService.formats(call.getArgument(2, FieldForm.class).getOptionsText());
            return null;
        }).when(fields).addField(42L, 123L, form, null, null);

        var controller = new AdminController(stores, null, mock(NuvemshopApiClient.class), null, limits,
                fields, null, null, null, new Messages(messageSource()), null, null);
        var model = new ExtendedModelMap();
        var previousLocale = LocaleContextHolder.getLocaleContext();
        try {
            LocaleContextHolder.setLocale(Locale.forLanguageTag(languageTag));

            var view = controller.addField(123L, form, new BeanPropertyBindingResult(form, "fieldForm"),
                    null, null, session, model, new RedirectAttributesModelMap());

            assertThat(view).isEqualTo("admin/fields");
            assertThat(model).containsEntry("error", expected).containsEntry("fieldForm", form);
        } finally {
            LocaleContextHolder.setLocaleContext(previousLocale);
        }
    }

    @ParameterizedTest
    @CsvSource(value = {
            "es-AR|Si dejás el campo vacío, se aceptan todos esos formatos.|90 días después del pedido",
            "pt-BR|Se o campo ficar em branco, todos esses formatos serão aceitos.|90 dias após o pedido"
    }, delimiter = '|')
    void describesTheSupportedFormatsInTemplateAndPlanHelp(String languageTag, String emptyHint, String retention) {
        var source = messageSource();
        var locale = Locale.forLanguageTag(languageTag);
        var template = source.getMessage("template.formats.help", null, locale);
        var billing = source.getMessage("billing.uploads.description", null, locale);
        var defaultFormats = BuyerUploadService.formats("").toArray(String[]::new);

        assertThat(template.toUpperCase(Locale.ROOT)).contains(defaultFormats);
        assertThat(template).contains(emptyHint);
        assertThat(billing.toUpperCase(Locale.ROOT)).contains(defaultFormats);
        assertThat(billing).contains("HEIC/HEIF", "10 MB", "2 GB", "20 MB", "10 GB", retention);
    }

    private static ResourceBundleMessageSource messageSource() {
        var source = new ResourceBundleMessageSource();
        source.setBasename("messages");
        source.setDefaultEncoding("UTF-8");
        source.setFallbackToSystemLocale(false);
        return source;
    }
}
