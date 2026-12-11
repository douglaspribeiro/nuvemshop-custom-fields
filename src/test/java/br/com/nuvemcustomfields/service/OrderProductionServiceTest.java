package br.com.nuvemcustomfields.service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import static org.mockito.ArgumentMatchers.anyList;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import br.com.nuvemcustomfields.dto.PersonalizedOrderSummary;
import br.com.nuvemcustomfields.entity.BuyerStorageProvider;
import br.com.nuvemcustomfields.entity.PlanType;
import br.com.nuvemcustomfields.entity.Store;
import br.com.nuvemcustomfields.i18n.Messages;
import br.com.nuvemcustomfields.properties.NuvemshopProperties;
import java.util.ArrayList;
import java.util.List;
import br.com.nuvemcustomfields.entity.OrderProductionStatus.State;
import java.time.LocalDate;
import org.apache.pdfbox.pdmodel.font.PDType1Font;
import org.apache.pdfbox.pdmodel.font.Standard14Fonts;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpStatus;
import org.springframework.web.server.ResponseStatusException;

class OrderProductionServiceTest {

    private static final LocalDate TODAY = LocalDate.of(2026, 11, 29);

    @Test
    void windowDefaultsTo30InclusiveDaysAndCapsAt90Days() {
        var defaultWindow = OrderProductionService.Window.resolve(null, null, TODAY);
        assertThat(defaultWindow.from()).isEqualTo(TODAY.minusDays(29));
        assertThat(defaultWindow.to()).isEqualTo(TODAY);

        var maxWindow = OrderProductionService.Window.resolve(TODAY.minusDays(89), TODAY, TODAY);
        assertThat(maxWindow.from()).isEqualTo(TODAY.minusDays(89));
        assertThat(maxWindow.to()).isEqualTo(TODAY);

        assertThatThrownBy(() -> OrderProductionService.Window.resolve(TODAY.minusDays(90), TODAY, TODAY))
                .isInstanceOf(ResponseStatusException.class)
                .extracting(ex -> ((ResponseStatusException) ex).getStatusCode())
                .isEqualTo(HttpStatus.BAD_REQUEST);

        assertThatThrownBy(() -> OrderProductionService.Window.resolve(TODAY, TODAY.minusDays(1), TODAY))
                .isInstanceOf(ResponseStatusException.class)
                .extracting(ex -> ((ResponseStatusException) ex).getStatusCode())
                .isEqualTo(HttpStatus.BAD_REQUEST);

        assertThatThrownBy(() -> OrderProductionService.Window.resolve(TODAY.minusDays(5), TODAY.plusDays(1), TODAY))
                .isInstanceOf(ResponseStatusException.class)
                .extracting(ex -> ((ResponseStatusException) ex).getStatusCode())
                .isEqualTo(HttpStatus.BAD_REQUEST);
    }

    @Test
    void parsesStatusAndRejectsInvalidValues() {
        assertThat(OrderProductionService.parseStatus(null)).isNull();
        assertThat(OrderProductionService.parseStatus("  ")).isNull();
        assertThat(OrderProductionService.parseStatus("ALL")).isNull();
        assertThat(OrderProductionService.parseStatus("pending")).isEqualTo(State.PENDING);
        assertThat(OrderProductionService.parseStatus("IN_PRODUCTION")).isEqualTo(State.IN_PRODUCTION);
        assertThat(OrderProductionService.parseStatus("produced")).isEqualTo(State.PRODUCED);

        assertThatThrownBy(() -> OrderProductionService.parseStatus("SHIPPED"))
                .isInstanceOf(ResponseStatusException.class)
                .extracting(ex -> ((ResponseStatusException) ex).getStatusCode())
                .isEqualTo(HttpStatus.BAD_REQUEST);

        assertThatThrownBy(() -> OrderProductionService.requireStatus("ALL"))
                .isInstanceOf(ResponseStatusException.class)
                .extracting(ex -> ((ResponseStatusException) ex).getStatusCode())
                .isEqualTo(HttpStatus.BAD_REQUEST);
    }

    @Test
    void sanitizesZipFileNamesAndOrderNumbersAgainstPathTraversal() {
        assertThat(OrderProductionExportService.safeOrderNumber("1042", 1L)).isEqualTo("1042");
        assertThat(OrderProductionExportService.safeOrderNumber("../../etc", 99L)).isEqualTo("etc");
        assertThat(OrderProductionExportService.safeOrderNumber("///", 99L)).isEqualTo("99");

        assertThat(OrderProductionExportService.safeFileName("../../etc/passwd")).isEqualTo("passwd");
        assertThat(OrderProductionExportService.safeFileName("C:\\temp\\..\\arte final.png")).isEqualTo("arte final.png");
        assertThat(OrderProductionExportService.safeFileName("...hidden")).isEqualTo("hidden");
        assertThat(OrderProductionExportService.safeFileName("   ")).isEqualTo("arquivo");
        assertThat(OrderProductionExportService.safeFileName("a".repeat(150) + ".png"))
                .hasSize(120)
                .endsWith(".png");
    }

    @Test
    void neutralizesSpreadsheetFormulasAndEncodesPdfTextSafely() {
        assertThat(OrderProductionExportService.sanitizeSpreadsheetText("=1+1")).isEqualTo("'=1+1");
        assertThat(OrderProductionExportService.sanitizeSpreadsheetText(" +cmd")).isEqualTo("' +cmd");
        assertThat(OrderProductionExportService.sanitizeSpreadsheetText("-2+3")).isEqualTo("'-2+3");
        assertThat(OrderProductionExportService.sanitizeSpreadsheetText("@SUM(A1)")).isEqualTo("'@SUM(A1)");
        assertThat(OrderProductionExportService.sanitizeSpreadsheetText("\t=1")).isEqualTo("'\t=1");
        assertThat(OrderProductionExportService.sanitizeSpreadsheetText("João & María")).isEqualTo("João & María");

        var font = new PDType1Font(Standard14Fonts.FontName.HELVETICA);
        String encoded = OrderProductionExportService.pdfSafe("Produção: João, María, año ¡Listo! 🎨", font);
        assertThat(encoded).contains("Produção: João, María, año ¡Listo!");
        assertThat(encoded).doesNotContain("🎨");
    }

    @Test
    void enforcesZipFileCountAndTotalByteLimits() {
        var uploads = mock(BuyerUploadService.class);
        var exporter = new OrderProductionExportService(mock(Messages.class), uploads, mock(NuvemshopProperties.class));
        var store = new Store();
        store.setStoreId(55L);
        store.setPlan(PlanType.PREMIUM_ULTRA);

        // > 200 files -> 413 PAYLOAD_TOO_LARGE
        List<PersonalizedOrderSummary.Upload> tooMany = new ArrayList<>();
        for (int i = 0; i <= OrderProductionExportService.MAX_ZIP_FILES; i++) {
            tooMany.add(new PersonalizedOrderSummary.Upload("id-" + i, "file-" + i + ".png"));
        }
        var orderTooMany = new OrderProductionService.Order(
                new PersonalizedOrderSummary(1L, "1", "2026-11-29T10:00:00Z", List.of(
                        new PersonalizedOrderSummary.Item(1, "10", "Prod", null, 1, List.of(), List.of(),
                                List.of(new PersonalizedOrderSummary.Property("Arte", "", tooMany)))
                )), State.PENDING, null);
        assertThatThrownBy(() -> exporter.prepareZip(store, List.of(orderTooMany), null))
                .isInstanceOf(ResponseStatusException.class)
                .extracting(ex -> ((ResponseStatusException) ex).getStatusCode())
                .isEqualTo(HttpStatus.PAYLOAD_TOO_LARGE);

        // > 250 MB -> 413 PAYLOAD_TOO_LARGE (rejected before reserving download traffic)
        var singleUpload = new PersonalizedOrderSummary.Upload("big-id", "big.png");
        var orderTooBig = new OrderProductionService.Order(
                new PersonalizedOrderSummary(2L, "2", "2026-11-29T10:00:00Z", List.of(
                        new PersonalizedOrderSummary.Item(1, "10", "Prod", null, 1, List.of(), List.of("big-id"),
                                List.of(new PersonalizedOrderSummary.Property("Arte", "", List.of(singleUpload))))
                )), State.PENDING, null);
        when(uploads.archive(eq(55L), anyList(), eq(OrderProductionExportService.MAX_ZIP_BYTES)))
                .thenThrow(new BuyerUploadLedger.Rejected("upload.archive.limit"));
        assertThatThrownBy(() -> exporter.prepareZip(store, List.of(orderTooBig), null))
                .isInstanceOf(ResponseStatusException.class)
                .extracting(ex -> ((ResponseStatusException) ex).getStatusCode())
                .isEqualTo(HttpStatus.PAYLOAD_TOO_LARGE);
    }

    @Test
    void mapsStoreCountryToExpectedTimezone() {
        var mx = new Store(); mx.setStoreCountryCode("MX");
        var ar = new Store(); ar.setStoreCountryCode("AR");
        var br = new Store(); br.setStoreCountryCode("BR");
        assertThat(OrderProductionExportService.zoneFor(mx).getId()).isEqualTo("America/Mexico_City");
        assertThat(OrderProductionExportService.zoneFor(ar).getId()).isEqualTo("America/Argentina/Buenos_Aires");
        assertThat(OrderProductionExportService.zoneFor(br).getId()).isEqualTo("America/Sao_Paulo");
    }
}
