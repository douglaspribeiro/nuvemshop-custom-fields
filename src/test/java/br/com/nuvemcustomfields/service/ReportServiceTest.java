package br.com.nuvemcustomfields.service;

import br.com.nuvemcustomfields.entity.*;
import br.com.nuvemcustomfields.repository.*;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.Test;
import java.util.List;
import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.*;

class ReportServiceTest {
    @Test
    void acceptsWriteOrdersButDoesNotQueryOrdersWithoutPermission() {
        var rules = mock(PersonalizationRuleRepository.class);
        var fields = mock(PersonalizationFieldRepository.class);
        var api = mock(NuvemshopApiClient.class);
        var store = new Store();
        store.setStoreId(1L);
        store.setScope("read_products, write_orders_other");
        var service = new ReportService(rules, fields, api);
        assertThat(service.dashboard(store).ordersAvailable()).isFalse();
        verifyNoInteractions(api);

        store.setScope("read_products, write_orders ");
        when(api.listRecentOrders(store)).thenReturn(new ObjectMapper().createArrayNode());
        var summary = service.dashboard(store);
        assertThat(summary.ordersAvailable()).isTrue();
        assertThat(summary.personalizedOrders()).isEmpty();
    }

    @org.junit.jupiter.params.ParameterizedTest
    @org.junit.jupiter.params.provider.ValueSource(ints = {401, 403, 404, 500})
    void apiErrorsAreUnavailableInsteadOfZeroOrders(int status) {
        var rules = mock(PersonalizationRuleRepository.class);
        var fields = mock(PersonalizationFieldRepository.class);
        var api = mock(NuvemshopApiClient.class);
        var store = new Store(); store.setStoreId(1L); store.setScope("read_orders");
        when(api.listRecentOrders(store)).thenThrow(new org.springframework.web.client.HttpClientErrorException(
                org.springframework.http.HttpStatusCode.valueOf(status)));
        var summary = new ReportService(rules, fields, api).dashboard(store);
        assertThat(summary.ordersAvailable()).isFalse();
        assertThat(summary.ordersUnavailableReason()).isEqualTo("load_failed");
    }

    @Test
    void orderLookupRequiresPermissionAndAValidNumber() {
        var api = mock(NuvemshopApiClient.class);
        var service = new ReportService(mock(PersonalizationRuleRepository.class),
                mock(PersonalizationFieldRepository.class), api);
        var store = new Store();
        store.setStoreId(1L);
        assertThat(service.dashboard(store, "123").ordersAvailable()).isFalse();
        store.setScope("read_orders");
        assertThat(service.dashboard(store, "abc").ordersUnavailableReason()).isEqualTo("invalid_number");
        verifyNoInteractions(api);
    }

    @Test void malformedResponseIsUnavailableButEmptyArrayIsKnownEmpty() throws Exception {
        var rules = mock(PersonalizationRuleRepository.class);
        var fields = mock(PersonalizationFieldRepository.class);
        var api = mock(NuvemshopApiClient.class);
        var store = new Store(); store.setStoreId(1L); store.setScope("read_orders");
        var service = new ReportService(rules, fields, api);
        when(api.listRecentOrders(store)).thenReturn(new ObjectMapper().readTree("{}"));
        assertThat(service.dashboard(store).ordersAvailable()).isFalse();
        when(api.listRecentOrders(store)).thenReturn(new ObjectMapper().readTree("[]"));
        assertThat(service.dashboard(store).ordersAvailable()).isTrue();
        assertThat(service.dashboard(store).personalizedOrders()).isEmpty();
    }

    @Test void nullAndMetadataAreNotCustomerTextButMultipleChoicesAndZeroArePreserved() throws Exception {
        var rule=new PersonalizationRule();rule.setProductId(100L);
        var field=new PersonalizationField();field.setRule(rule);field.setLabel("Resposta");
        var matcher=new OrderPersonalization(List.of(field));var json=new ObjectMapper();
        assertThat(matcher.productProperties(json.readTree("{\"product_id\":100,\"properties\":{\"Resposta\":null}}"))).isEmpty();
        assertThat(matcher.productProperties(json.readTree("{\"product_id\":100,\"properties\":{\"Resposta\":{\"id\":123}}}"))).isEmpty();
        assertThat(matcher.productProperties(json.readTree("{\"product_id\":100,\"properties\":{\"Resposta\":[\"Azul\",\"Verde\"]}}")))
                .containsExactly("Resposta: Azul, Verde");
        assertThat(matcher.productProperties(json.readTree("{\"product_id\":100,\"properties\":[{\"name\":\"Resposta\",\"value\":0}]}")))
                .containsExactly("Resposta: 0");
    }

    @Test void temporalOrderDisplaysTheBuyerValueAndKeepsTheCanonicalPropertyOnTheItem() throws Exception {
        var rule = new PersonalizationRule();
        rule.setProductId(100L);
        var field = new PersonalizationField();
        field.setRule(rule);
        field.setLabel("Retirada");
        field.setFieldType(FieldType.DATE_TIME);
        var product = new ObjectMapper().readTree("""
            {"product_id":100,"properties":{
                "Retirada":"29/02/2028 09:00 (America/Sao_Paulo)",
                "_ncf_temporal_42":"2028-02-29T12:00:00.000Z"
            }}
            """);
        assertThat(new OrderPersonalization(List.of(field)).productProperties(product))
                .containsExactly("Retirada: 29/02/2028 09:00 (America/Sao_Paulo)");
        assertThat(product.path("properties").path("_ncf_temporal_42").asText())
                .isEqualTo("2028-02-29T12:00:00.000Z");
    }

    @Test
    void displaysCustomerTextOnlyForConfiguredProductFields() throws Exception {
        var rules = mock(PersonalizationRuleRepository.class);
        var fields = mock(PersonalizationFieldRepository.class);
        var api = mock(NuvemshopApiClient.class);
        var store = new Store();
        store.setStoreId(1163485L);
        store.setScope("read_orders");
        var rule = new PersonalizationRule();
        rule.setProductId(375508189L);
        var field = new PersonalizationField();
        field.setRule(rule);
        field.setLabel("Nome ou Frase para gravar");
        when(fields.findWithRuleByStoreId(1163485L)).thenReturn(List.of(field));
        when(api.listRecentOrders(store)).thenReturn(new ObjectMapper().readTree("""
            [
              {"number":64800,"products":[{"product_id":373650805,"properties":{"gift":"25533"}}]},
              {"number":64801,"products":[{"product_id":375508189,"properties":{"gift":"25533","Nome ou Frase para gravar":"Ana Maria","_ncf_file_1":"arte.png — NCF-FILE:00000000-0000-4000-8000-000000000001"}}]},
              {"number":64802,"products":[{"product_id":375508189,"properties":[{"name":"Nome ou Frase para gravar","value":"Feliz aniversário"}]}]},
              {"number":64803,"products":[{"product_id":373650805,"properties":{"Nome ou Frase para gravar":"Outro app"}}]}
            ]
            """));
        var result = new ReportService(rules, fields, api).dashboard(store).personalizedOrders();
        assertThat(result).extracting(o -> o.number()).containsExactly("64801", "64802");
        assertThat(result.get(0).items().getFirst().properties()).containsExactly("Nome ou Frase para gravar: Ana Maria");
        assertThat(result.get(0).items().getFirst().uploadIds()).containsExactly("00000000-0000-4000-8000-000000000001");
        assertThat(result.get(1).items().getFirst().uploadIds()).isEmpty();
        assertThat(result.get(1).items().getFirst().properties()).containsExactly("Nome ou Frase para gravar: Feliz aniversário");
    }
    @org.junit.jupiter.params.ParameterizedTest
    @org.junit.jupiter.params.provider.ValueSource(strings = {"pt-BR", "es"})
    void temporalOrdersReachDashboardAndCsvInStoreLanguage(String language) throws Exception {
        var rules = mock(PersonalizationRuleRepository.class);
        var fields = mock(PersonalizationFieldRepository.class);
        var api = mock(NuvemshopApiClient.class);
        var store = new Store(); store.setStoreId(1L); store.setScope("read_orders");
        var rule = new PersonalizationRule(); rule.setProductId(100L);
        String[] labels = language.equals("es") ? new String[]{"Fecha", "Hora", "Fecha y hora"}
                : new String[]{"Data", "Hora", "Data e hora"};
        var configured = new java.util.ArrayList<PersonalizationField>();
        var types = new FieldType[]{FieldType.DATE, FieldType.TIME, FieldType.DATE_TIME};
        for (int i = 0; i < types.length; i++) {
            var field = new PersonalizationField(); field.setRule(rule); field.setLabel(labels[i]); field.setFieldType(types[i]);
            configured.add(field);
        }
        when(fields.findWithRuleByStoreId(1L)).thenReturn(configured);
        var mapper = new ObjectMapper();
        var order = mapper.readTree("""
            [{"id":5,"number":123,"products":[{"product_id":100,"name":"Produto","quantity":1,
              "properties":{"%s":"29/02/2028","_ncf_temporal_1":"2028-02-29",
              "%s":"09:30","_ncf_temporal_2":"09:30",
              "%s":"29/02/2028 09:30 (America/Sao_Paulo)","_ncf_temporal_3":"2028-02-29T12:30:00.000Z"}}]}]
            """.formatted(labels[0], labels[1], labels[2]));
        when(api.listRecentOrders(store)).thenReturn(order);
        var reports = new ReportService(rules, fields, api);
        var item = reports.dashboard(store).personalizedOrders().getFirst().items().getFirst();
        assertThat(item.properties()).containsExactly(labels[0] + ": 29/02/2028", labels[1] + ": 09:30",
                labels[2] + ": 29/02/2028 09:30 (America/Sao_Paulo)");
        var raw = order.get(0).path("products").get(0).path("properties");
        assertThat(raw.path("_ncf_temporal_1").asText()).isEqualTo("2028-02-29");
        assertThat(raw.path("_ncf_temporal_2").asText()).isEqualTo("09:30");
        assertThat(raw.path("_ncf_temporal_3").asText()).isEqualTo("2028-02-29T12:30:00.000Z");

        var source = new org.springframework.context.support.ResourceBundleMessageSource();
        source.setBasename("messages"); source.setDefaultEncoding("UTF-8");
        var locale = java.util.Locale.forLanguageTag(language);
        assertThat(source.getMessage("field.type.DATE", null, locale)).isEqualTo(labels[0]);
        assertThat(source.getMessage("field.type.TIME", null, locale)).isEqualTo(labels[1]);
        assertThat(source.getMessage("field.type.DATE_TIME", null, locale)).isEqualTo(labels[2]);
        var stores = mock(AdminStoreService.class);
        var session = new org.springframework.mock.web.MockHttpSession();
        when(stores.requireCurrentStore(session)).thenReturn(store);
        var response = new org.springframework.mock.web.MockHttpServletResponse();
        try {
            org.springframework.context.i18n.LocaleContextHolder.setLocale(locale);
            new br.com.nuvemcustomfields.controller.PersonalizedOrdersExportController(stores, reports,
                    new br.com.nuvemcustomfields.i18n.Messages(source),
                    mock(OrderProductionService.class), mock(OrderProductionExportService.class))
                    .exportCsv(null, null, null, null, session, response);
        } finally { org.springframework.context.i18n.LocaleContextHolder.resetLocaleContext(); }
        String csv = response.getContentAsString();
        assertThat(csv).contains(language.equals("es") ? "Respuesta" : "Resposta", labels[0], labels[1], labels[2],
                "29/02/2028", "09:30", "29/02/2028 09:30 (America/Sao_Paulo)")
                .doesNotContain("_ncf_temporal_");
    }

}
