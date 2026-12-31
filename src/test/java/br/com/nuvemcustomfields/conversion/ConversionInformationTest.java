package br.com.nuvemcustomfields.conversion;

import br.com.nuvemcustomfields.conversion.InformationContent.Kind;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;
import org.junit.jupiter.params.provider.NullAndEmptySource;
import org.junit.jupiter.params.provider.ValueSource;
import org.mockito.ArgumentMatchers;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.RowMapper;
import org.springframework.web.server.ResponseStatusException;

import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

class ConversionInformationTest {
    private static final long PRODUCT = 900001;
    private static final ConversionSession SESSION = new ConversionSession(ConversionFixture.BR.storeId, "installation", "csrf");
    private static final InformationContent POLICY = new InformationContent("Trocas", "Prazo: 7 dias", "https://example.test/trocas", null);
    private final JdbcTemplate jdbc = mock(JdbcTemplate.class);
    private final ConversionCampaigns campaigns = mock(ConversionCampaigns.class);
    private final ConversionInformation information = new ConversionInformation(campaigns, ConversionTestAccess.fixtureCatalog(), jdbc);

    @Test
    void savesFirstDraftWithInstallationProductAndKindScope() {
        information.save(SESSION, PRODUCT, Kind.POLICY, 0, POLICY);
        var ordered = inOrder(campaigns, jdbc);
        ordered.verify(campaigns).requireOwner(SESSION, true);
        ordered.verify(jdbc).query(contains("installation_id = ? AND product_id = ?"), ArgumentMatchers.<RowMapper<ConversionInformation.Component>>any(),
                eq("installation"), eq(PRODUCT), eq("POLICY"));
        ordered.verify(jdbc).update(contains("INSERT INTO conversion_information_components"), eq("installation"), eq(PRODUCT),
                eq("POLICY"), eq("Trocas"), eq("Prazo: 7 dias"), eq("https://example.test/trocas"), isNull());
    }

    @Test
    void editsOnlyDraftColumnsAndRejectsAStaleOrForeignRevision() {
        row(Kind.POLICY, new ConversionInformation.Component(Kind.POLICY, 2, POLICY, POLICY, true));
        var changed = new InformationContent("Devolução", "Consulte as condições.", POLICY.url(), null);
        information.save(SESSION, PRODUCT, Kind.POLICY, 2, changed);
        verify(jdbc).update(argThat(sql -> sql.contains("SET revision = revision + 1, draft_title")
                        && !sql.contains("published")), eq("Devolução"), eq("Consulte as condições."), eq(POLICY.url()),
                isNull(), eq("installation"), eq(PRODUCT), eq("POLICY"));

        assertThatThrownBy(() -> information.save(SESSION, PRODUCT, Kind.POLICY, 1, changed))
                .hasMessage("conversion.error.stale");
        var foreign = new ConversionSession(SESSION.storeId(), "other-installation", SESSION.csrf());
        assertThatThrownBy(() -> information.save(foreign, PRODUCT, Kind.POLICY, 2, changed))
                .hasMessage("conversion.error.stale");
    }

    @Test
    void publishesOnlyTheSelectedSnapshotAndPausesOnlyThatComponent() {
        row(Kind.POLICY, new ConversionInformation.Component(Kind.POLICY, 2, POLICY, null, false));
        when(campaigns.pilotPlan(SESSION)).thenReturn(new ConversionInstallation.PilotPlan(ConversionInstallation.PilotPhase.PREVIEW, null, true));
        information.change(SESSION, PRODUCT, Kind.POLICY, 2, true);
        verify(jdbc).update(contains("published_title = draft_title"), eq("installation"), eq(PRODUCT), eq("POLICY"));

        row(Kind.POLICY, new ConversionInformation.Component(Kind.POLICY, 3, POLICY, POLICY, true));
        information.change(SESSION, PRODUCT, Kind.POLICY, 3, false);
        verify(jdbc).update(contains("enabled = FALSE"), eq("installation"), eq(PRODUCT), eq("POLICY"));
    }

    @Test
    void hidesExistingPublicationsWhenPilotAccessEndsAndKeepsDrafts() {
        when(jdbc.query(contains("installation_id = ? AND product_id = ?"), ArgumentMatchers.<RowMapper<ConversionInformation.Component>>any(),
                eq("installation"), eq(PRODUCT)))
                .thenReturn(List.of(new ConversionInformation.Component(Kind.POLICY, 2, POLICY, POLICY, true)));
        when(campaigns.pilotPlan(SESSION)).thenReturn(new ConversionInstallation.PilotPlan(ConversionInstallation.PilotPhase.ENDED, null));
        var page = information.page(SESSION, PRODUCT);
        assertThat(page.access()).isFalse();
        assertThat(page.components()).hasSize(Kind.values().length)
                .anySatisfy(component -> assertThat(component.draft()).isEqualTo(POLICY));
    }

    @ParameterizedTest
    @EnumSource(value = Kind.class, names = {"COUPON", "WHEEL"})
    void disallowsPublishingCaptureEvenWithACompleteDraft(Kind kind) {
        var content = new InformationContent("Ofertas", "Enviar novidades", "https://example.test/dados", "Benefício de teste.");
        row(kind, new ConversionInformation.Component(kind, 1, content, null, false));
        assertThatThrownBy(() -> information.change(SESSION, PRODUCT, kind, 1, true))
                .hasMessage("conversion.info.capture.wait");
        verify(jdbc).query(contains("AND kind = ?"), ArgumentMatchers.<RowMapper<ConversionInformation.Component>>any(), eq("installation"), eq(PRODUCT), eq(kind.name()));
        verifyNoMoreInteractions(jdbc);
    }

    @Test
    void rejectsDirectPublicationAfterAccessEnds() {
        row(Kind.POLICY, new ConversionInformation.Component(Kind.POLICY, 1, POLICY, null, false));
        when(campaigns.pilotPlan(SESSION)).thenReturn(new ConversionInstallation.PilotPlan(ConversionInstallation.PilotPhase.ENDED, null));
        assertThatThrownBy(() -> information.change(SESSION, PRODUCT, Kind.POLICY, 1, true))
                .hasMessage("conversion.pilot.accessEnded");
        verify(jdbc).query(contains("AND kind = ?"), ArgumentMatchers.<RowMapper<ConversionInformation.Component>>any(), eq("installation"), eq(PRODUCT), eq("POLICY"));
        verifyNoMoreInteractions(jdbc);
    }

    @Test
    void validatesTheFixtureProductBeforeReadingOrWritingComponents() {
        assertThatThrownBy(() -> information.save(SESSION, 900004, Kind.POLICY, 0, POLICY))
                .isInstanceOfSatisfying(ResponseStatusException.class, e -> assertThat(e.getStatusCode().value()).isEqualTo(404));
        verifyNoInteractions(jdbc);
    }

    @Test
    void validatesStructuredContentAndRefusesDuplicateOrInvalidRows() {
        var faq = new InformationContent("FAQ", " Pergunta | Resposta\n Outra | Mais ", null, null);
        assertThat(InformationContent.validated(Kind.FAQ, faq).rows())
                .containsExactly(List.of("Pergunta", "Resposta"), List.of("Outra", "Mais"));
        assertThatThrownBy(() -> InformationContent.validated(Kind.FAQ,
                new InformationContent("FAQ", "A|B\na|C", null, null))).hasMessage("conversion.info.error.faq");
        var sizes = new InformationContent("Medidas", "P|42,5|60\nM|48|64", null, null);
        assertThat(InformationContent.validated(Kind.SIZE, sizes).rows()).hasSize(2);
        assertThatThrownBy(() -> InformationContent.validated(Kind.SIZE,
                new InformationContent("Medidas", "P|0|60", null, null))).hasMessage("conversion.info.error.size");
    }

    @Test
    void limitsReviewToSourceAndRequiresCaptureTerms() {
        var review = new InformationContent("Compra verificada", "Inventado", "https://example.test/avaliacoes", "Código");
        assertThat(InformationContent.validated(Kind.REVIEW, review))
                .isEqualTo(new InformationContent("", "", review.url(), null));
        assertThatThrownBy(() -> InformationContent.validated(Kind.POLICY,
                new InformationContent("Política", "Regras", "javascript:alert(1)", null)))
                .hasMessage("conversion.info.error.url");
        assertThatThrownBy(() -> InformationContent.validated(Kind.COUPON,
                new InformationContent("Cupom", "Enviar ofertas", "https://example.test/dados", "")))
                .hasMessage("conversion.info.error.benefit");
    }

    @ParameterizedTest
    @NullAndEmptySource
    @ValueSource(strings = {"javascript:alert(1)", "http://example.test/reviews", "https://user@example.test/reviews"})
    void refusesMissingOrInvalidReviewSourceDuringSaveAndPublication(String url) {
        var content = new InformationContent("Compra verificada", "", url, null);
        when(campaigns.pilotPlan(SESSION)).thenReturn(new ConversionInstallation.PilotPlan(ConversionInstallation.PilotPhase.PREVIEW, null, true));
        assertThatThrownBy(() -> information.save(SESSION, PRODUCT, Kind.REVIEW, 0, content))
                .hasMessage("conversion.info.error.url");
        var row = new ConversionInformation.Component(Kind.REVIEW, 1, content, content, true);
        assertThat(row.visible()).isFalse();
        row(Kind.REVIEW, row);
        assertThatThrownBy(() -> information.change(SESSION, PRODUCT, Kind.REVIEW, 1, true))
                .hasMessage("conversion.info.error.url");
        verify(jdbc, times(2)).query(contains("AND kind = ?"), ArgumentMatchers.<RowMapper<ConversionInformation.Component>>any(),
                eq("installation"), eq(PRODUCT), eq("REVIEW"));
        verifyNoMoreInteractions(jdbc);
    }

    private void row(Kind kind, ConversionInformation.Component component) {
        when(jdbc.query(contains("AND kind = ?"), ArgumentMatchers.<RowMapper<ConversionInformation.Component>>any(), eq("installation"), eq(PRODUCT), eq(kind.name())))
                .thenReturn(List.of(component));
    }
}
