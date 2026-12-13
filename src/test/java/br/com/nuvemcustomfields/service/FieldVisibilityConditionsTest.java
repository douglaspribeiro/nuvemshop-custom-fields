package br.com.nuvemcustomfields.service;
import br.com.nuvemcustomfields.testsupport.ReleaseFlagFixture;
import static br.com.nuvemcustomfields.service.GlobalReleaseFlags.Flag.*;


import br.com.nuvemcustomfields.dto.FieldForm;
import br.com.nuvemcustomfields.dto.FieldResponse;
import br.com.nuvemcustomfields.entity.FieldType;
import br.com.nuvemcustomfields.entity.PersonalizationField;
import br.com.nuvemcustomfields.entity.PersonalizationRule;
import br.com.nuvemcustomfields.repository.PersonalizationFieldRepository;
import br.com.nuvemcustomfields.repository.PersonalizationRuleRepository;
import br.com.nuvemcustomfields.repository.StoreRepository;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.Optional;
import org.junit.jupiter.api.Test;
import org.springframework.test.util.ReflectionTestUtils;
import org.thymeleaf.context.Context;
import org.thymeleaf.spring6.SpringTemplateEngine;
import org.thymeleaf.templateresolver.ClassLoaderTemplateResolver;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

class FieldVisibilityConditionsTest {
    private final PersonalizationField source = field(1L, "Personalizar?", FieldType.SELECT);
    private final PersonalizationField target = field(2L, "Nome", FieldType.TEXT);
    private final PersonalizationRuleRepository rules = mock(PersonalizationRuleRepository.class);
    private final PersonalizationFieldRepository fields = mock(PersonalizationFieldRepository.class);
    private final StorefrontCache cache = mock(StorefrontCache.class);
    private final ReleaseFlagFixture release = new ReleaseFlagFixture();
    private final PersonalizationAdminService admin = release.inject(new PersonalizationAdminService(
            rules, fields, mock(OptionImageService.class), mock(PlanLimitService.class), mock(StoreRepository.class)));

    @Test
    void exactChoiceUsesPersistedOptionsAndKeepsSourceIdentityAfterReorderingAndRenaming() {
        source.setOptionsText("  Sí  \nsí\nSi\nNão");
        target.setConditionSourceId(1L);
        target.setConditionOption("Sí");
        source.setLabel("Deseja personalizar?");

        FieldVisibilityConditions.validate(List.of(target, source));

        var payload = FieldResponse.from(target);
        assertThat(payload.visibilityCondition()).isEqualTo(new FieldResponse.VisibilityCondition(1L, "Sí"));
        assertThat(FieldResponse.from(source).options()).containsExactly("Sí", "sí", "Si", "Não");
    }

    @Test
    void rejectsForeignSourcesAndDuplicateOrNonliteralOption() {
        target.setConditionSourceId(1L);
        target.setConditionOption("Sí");
        source.setOptionsText("sí\nSi");
        invalid(List.of(source, target));
        source.setOptionsText("Sí\n  Sí  ");
        invalid(List.of(source, target));
        source.setOptionsText("Sí");
        invalid(List.of(target));
        target.setConditionOption(" Sí ");
        invalid(List.of(source, target));
    }

    @Test
    void rejectsSelfReferencesUnsupportedTypesAndSharedCartKeys() {
        source.setOptionsText("Sí");
        target.setConditionSourceId(2L);
        target.setConditionOption("Sí");
        invalid(List.of(source, target));
        target.setConditionSourceId(1L);
        target.setFieldType(FieldType.FILE_UPLOAD);
        invalid(List.of(source, target));
        target.setFieldType(FieldType.TEXT);
        target.setLabel("Nome [impresso]");
        invalid(List.of(source, target, field(3L, "Nome (impresso)", FieldType.TEXT)));
    }

    @Test
    void updateValidatesFinalProductAndInvalidatesCacheOnlyOnSuccessfulSave() {
        var rule = new PersonalizationRule();
        rule.getFields().addAll(List.of(source, target));
        source.setOptionsText("Sí\nNo");
        when(rules.findWithFieldsByStoreIdAndProductId(10L, 20L)).thenReturn(Optional.of(rule));
        release.set(FIELD_CONDITIONS, true);
        ReflectionTestUtils.setField(admin, "storefrontCache", cache);
        var draft = form("Nome", FieldType.TEXT);
        draft.setConditionEdited(true);
        draft.setConditionSourceId(1L);
        draft.setConditionOption("sí");

        assertThatThrownBy(() -> admin.updateField(10L, 20L, 2L, draft))
                .hasMessage(FieldVisibilityConditions.INVALID);
        verifyNoInteractions(fields, cache);

        draft.setConditionOption("Sí");
        admin.updateField(10L, 20L, 2L, draft);
        verify(fields).saveAndFlush(target);
        verify(cache).invalidateStoreAfterCommit(10L);
        assertThat(target.getConditionSourceId()).isEqualTo(1L);

        var sourceDraft = form("Personalizar?", FieldType.SELECT);
        sourceDraft.setOptionsText("No");
        assertThatThrownBy(() -> admin.updateField(10L, 20L, 1L, sourceDraft))
                .hasMessage(FieldVisibilityConditions.INVALID);
        assertThatThrownBy(() -> admin.deleteField(10L, 20L, 1L))
                .hasMessage(FieldVisibilityConditions.INVALID);
    }

    @Test
    void disabledEditorRejectsConditionEditsAndKeepsSavedRulesDuringOrdinaryEdits() {
        var rule = new PersonalizationRule();
        rule.getFields().addAll(List.of(source, target));
        source.setOptionsText("Sí\nNo");
        target.setConditionSourceId(1L);
        target.setConditionOption("Sí");
        when(rules.findWithFieldsByStoreIdAndProductId(10L, 20L)).thenReturn(Optional.of(rule));
        var draft = form("Nome", FieldType.TEXT);
        draft.setConditionEdited(true);
        draft.setConditionSourceId(1L);
        draft.setConditionOption("No");

        assertThatThrownBy(() -> admin.updateField(10L, 20L, 2L, draft)).hasMessage("field.conditions.unavailable");
        assertThat(target.getConditionOption()).isEqualTo("Sí");
        admin.updateField(10L, 20L, 2L, form("Novo nome", FieldType.TEXT));
        assertThat(target.getConditionOption()).isEqualTo("Sí");

        release.set(FIELD_CONDITIONS, true);
        admin.updateField(10L, 20L, 2L, draft);
        assertThat(target.getConditionOption()).isEqualTo("No");
    }

    @Test
    void globalToggleAppliesToBothStoresAndTemplatesCannotDropTheRule() {
        assertThat(admin.fieldConditionsAvailable(10L)).isFalse();
        release.set(FIELD_CONDITIONS, true);
        assertThat(admin.fieldConditionsAvailable(10L)).isTrue();
        assertThat(admin.fieldConditionsAvailable(11L)).isTrue();
        release.set(FIELD_CONDITIONS, false);
        assertThat(admin.fieldConditionsAvailable(10L)).isFalse();
        assertThat(admin.fieldConditionsAvailable(11L)).isFalse();
        release.set(FIELD_CONDITIONS, true);
        assertThat(admin.fieldConditionsAvailable(11L)).isTrue();

        FieldVisibilityConditions.requireTemplateCompatible(List.of(source, target));
        target.setConditionSourceId(1L);
        target.setConditionOption("Sí");
        assertThatThrownBy(() -> FieldVisibilityConditions.requireTemplateCompatible(List.of(source, target)))
                .isInstanceOf(StoreTemplateService.Invalid.class)
                .hasMessage(FieldVisibilityConditions.TEMPLATE);
    }

    @Test
    void editorRendersOnlySelectSourcesAndKeepsExactSavedSelection() {
        source.setOptionsText("Sí\nsí\nSi");
        target.setConditionSourceId(1L);
        target.setConditionOption("Sí");
        var rule = new PersonalizationRule();
        rule.getFields().addAll(List.of(target, source));
        var resolver = new ClassLoaderTemplateResolver();
        resolver.setPrefix("templates/");
        resolver.setSuffix(".html");
        resolver.setCharacterEncoding("UTF-8");
        var engine = new SpringTemplateEngine();
        engine.setTemplateResolver(resolver);

        var html = engine.process("fragments/field-editor", Set.of("conditions"),
                new Context(Locale.forLanguageTag("es-AR"),
                        Map.of("rule", rule, "draft", target, "targetId", 2L)));

        assertThat(html)
                .contains("value=\"1\"", "Personalizar?", "value=\"Sí\"", "selected=\"selected\"")
                .doesNotContain("value=\"2\"");
    }

    private void invalid(List<PersonalizationField> product) {
        assertThatThrownBy(() -> FieldVisibilityConditions.validate(product)).hasMessage(FieldVisibilityConditions.INVALID);
    }

    private static FieldForm form(String label, FieldType type) {
        var form = new FieldForm();
        form.setLabel(label);
        form.setFieldType(type);
        return form;
    }

    private static PersonalizationField field(Long id, String label, FieldType type) {
        var field = new PersonalizationField();
        ReflectionTestUtils.setField(field, "id", id);
        field.setLabel(label);
        field.setFieldType(type);
        return field;
    }
}
