package br.com.nuvemcustomfields.conversion;

import br.com.nuvemcustomfields.conversion.InformationContent.Kind;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.ui.ExtendedModelMap;
import org.springframework.web.server.ResponseStatusException;
import org.springframework.web.servlet.mvc.support.RedirectAttributesModelMap;

import java.util.Arrays;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.*;

class ConversionInformationEditorTest {
    private final ConversionInformation service = mock(ConversionInformation.class);
    private final ConversionInformationEditor editor = new ConversionInformationEditor(service, ConversionTestAccess.fixtureCatalog());

    @Test
    void separatesPublishedInformationFromDraftsAndPreventsCaptureSubmission() {
        var request = request(ConversionFixture.BR);
        var content = new InformationContent("Dúvidas", "Posso trocar?|Consulte a política.", null, null);
        var draft = new InformationContent("Novo <script>", "Dúvida|Outra resposta.", null, null);
        var capture = new InformationContent("Cupom", "Enviar novidades", "https://example.test/dados", "Oferta no futuro.");
        var review = new InformationContent("Avaliações do produto", "", "https://example.test/reviews", null);
        var sizes = new InformationContent("Medidas", "P|42|60", null, null);
        var records = List.of(new ConversionInformation.Component(Kind.FAQ, 2, draft, content, true),
                new ConversionInformation.Component(Kind.COUPON, 1, capture, null, false),
                new ConversionInformation.Component(Kind.REVIEW, 2, review, review, true),
                new ConversionInformation.Component(Kind.SIZE, 2, sizes, sizes, true));
        prepare(request, ConversionFixture.BR, records, true);
        var model = new ExtendedModelMap();
        var html = ConversionEditorTest.render(editor.edit(null, null, 1, request, model), request, model);
        assertThat(html).contains("Novo &lt;script&gt;", "Posso trocar?", "Outra resposta.", "Enviar novidades",
                        "Oferta no futuro.", "Consultar avaliações na fonte", "<caption>Medidas</caption>",
                        "scope=\"row\">P", "name=\"product\"", "type=\"email\" disabled")
                .doesNotContain("Novo <script>", "/COUPON/publish", "name=\"email\"", "Compra verificada");
        var buyer = html.substring(html.indexOf("id=\"info-buyer-title\""));
        assertThat(buyer).contains("Posso trocar?", "Fonte de avaliações").doesNotContain("Outra resposta.", "Cupom");
    }

    @Test
    void rendersSpanishLabelsAndAnEmptyBuyerPreviewWhenAccessEnds() {
        var request = request(ConversionFixture.AR);
        var sizes = new InformationContent("Visible only while active", "M|44|62", null, null);
        var records = Arrays.stream(Kind.values()).map(kind -> kind == Kind.SIZE
                ? new ConversionInformation.Component(kind, 2, sizes, sizes, true)
                : ConversionInformation.Component.empty(kind)).toList();
        prepare(request, ConversionFixture.AR, records, false);
        var model = new ExtendedModelMap();
        var html = ConversionEditorTest.render(editor.edit(900001L, null, 1, request, model), request, model);
        assertThat(html).contains("Tabla de medidas", "Fuente de reseñas", "Captación con ruleta",
                "Ningún componente visible en este producto.", "Visible only while active");
        assertThat(html.substring(html.indexOf("id=\"info-buyer-title\""))).doesNotContain("Visible only while active");
    }

    @ParameterizedTest
    @EnumSource(ConversionFixture.class)
    void declaresOnlyReviewSourceEvenIfSavedTitleClaimsVerifiedPurchase(ConversionFixture fixture) {
        var request = request(fixture);
        String untrusted = fixture == ConversionFixture.BR ? "Compra verificada" : "Compra confirmada";
        String label = fixture == ConversionFixture.BR ? "Fonte de avaliações" : "Fuente de reseñas";
        var review = new InformationContent(untrusted, "", "https://example.test/reviews", null);
        prepare(request, fixture, List.of(new ConversionInformation.Component(Kind.REVIEW, 2, review, review, true)), true);

        var model = new ExtendedModelMap();
        var html = ConversionEditorTest.render(editor.edit(null, null, 1, request, model), request, model);
        assertThat(html).doesNotContain(untrusted, "name=\"title\"");
        assertThat(html.substring(html.indexOf("id=\"info-buyer-title\"")))
                .contains("<h3>" + label + "</h3>", "https://example.test/reviews");
    }

    @ParameterizedTest
    @EnumSource(ConversionFixture.class)
    void hidesReviewWithAnInvalidSavedSourceFromBuyerPreview(ConversionFixture fixture) {
        var request = request(fixture);
        var review = new InformationContent("Compra verificada", "", "javascript:alert(1)", null);
        var component = new ConversionInformation.Component(Kind.REVIEW, 2, review, review, true);
        prepare(request, fixture, List.of(component), true);
        var model = new ExtendedModelMap();
        var html = ConversionEditorTest.render(editor.edit(null, null, 1, request, model), request, model);
        String guidance = fixture == ConversionFixture.BR ? "Informe um endereço HTTPS válido" : "Indica una dirección HTTPS válida";
        assertThat(html).contains(guidance).doesNotContain("href=\"javascript:", "Compra verificada");
        assertThat(html.substring(html.indexOf("id=\"info-buyer-title\"")))
                .doesNotContain("href=", "<h3>");
    }

    @Test
    void requiresSessionAndCsrfBeforeCallingTheService() {
        assertThatThrownBy(() -> editor.edit(null, null, 1, new MockHttpServletRequest(), new ExtendedModelMap()))
                .isInstanceOf(ResponseStatusException.class);
        assertThatThrownBy(() -> editor.change(900001, Kind.WHEEL, "publish", 1, "wrong",
                request(ConversionFixture.BR), new RedirectAttributesModelMap()))
                .isInstanceOf(ResponseStatusException.class);
        verifyNoInteractions(service);
    }

    private static MockHttpServletRequest request(ConversionFixture fixture) {
        var request = new MockHttpServletRequest();
        ConversionSession.start(request, fixture.storeId, fixture.name());
        return request;
    }

    private void prepare(MockHttpServletRequest request, ConversionFixture fixture,
                         List<ConversionInformation.Component> records, boolean access) {
        var owner = new ConversionCampaigns.Owner(fixture.storeName, fixture.name(), fixture.zone);
        when(service.page(ConversionSession.require(request), 900001)).thenReturn(new ConversionInformation.Page(owner, records, access));
    }
}
