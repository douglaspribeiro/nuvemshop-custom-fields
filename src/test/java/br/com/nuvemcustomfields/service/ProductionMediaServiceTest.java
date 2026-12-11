package br.com.nuvemcustomfields.service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.contains;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import br.com.nuvemcustomfields.dto.FieldResponse.ImageOptionResponse;
import br.com.nuvemcustomfields.dto.ImageOption;
import br.com.nuvemcustomfields.entity.PersonalizationField;
import br.com.nuvemcustomfields.entity.PersonalizationRule;
import br.com.nuvemcustomfields.properties.NuvemshopProperties;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.time.Instant;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.springframework.jdbc.core.JdbcTemplate;

class ProductionMediaServiceTest {
    private static final String ID = "00000000-0000-4000-8000-000000000009";
    private final JdbcTemplate jdbc = mock(JdbcTemplate.class);
    private final NuvemshopProperties properties = mock(NuvemshopProperties.class);
    private final ProductionMediaService service = new ProductionMediaService(jdbc, mock(OptionImageStorage.class), properties);
    private final ObjectMapper json = new ObjectMapper();
    private final Instant created = Instant.parse("2026-11-30T11:00:00Z");

    @Test
    void referencesOnlyTheSignedStoreProductVariantAndVisibleChoice() {
        when(properties.clientSecret()).thenReturn("unit-key");
        when(jdbc.queryForList(contains("select id from personalization_images"), eq(String.class), eq(5L), eq(ID)))
                .thenReturn(List.of(ID));
        var rule = mock(PersonalizationRule.class);
        when(rule.getStoreId()).thenReturn(5L);
        when(rule.getProductId()).thenReturn(21L);
        when(rule.isVariantRestricted()).thenReturn(true);
        when(rule.getVariantIds()).thenReturn(List.of(800L));
        var field = mock(PersonalizationField.class);
        when(field.getRule()).thenReturn(rule);
        when(field.getId()).thenReturn(7L);
        when(field.getLabel()).thenReturn("Capa");
        var option = mock(ImageOption.class);
        when(option.id()).thenReturn(ID);
        var described = service.describe(field, option, new ImageOptionResponse("Flores", "thumb", "image"));

        String token = described.productionVariantRefs().get(800L);
        assertThat(described.productionRef()).isNull();
        assertThat(service.choices(5, line(21, 800, "Flores", token), created))
                .containsExactly(new ProductionMediaService.Choice("Capa", "Flores", ID));
        assertThat(service.choices(5, line(21, 801, "Flores", token), created)).isEmpty();
        assertThat(service.choices(5, line(21, 800, "Outro", token), created)).isEmpty();
        assertThat(service.choices(5, line(25, 800, "Flores", token), created)).isEmpty();
        assertThat(service.choices(6, line(21, 800, "Flores", token), created)).isEmpty();
    }

    @Test
    void compositionRequiresApprovalAndAnActiveArtifactBoundToExactLine() {
        var line = json.createObjectNode();
        line.putObject("properties").put("_ncf_composition_v1", "NCF-FILE:" + ID);
        var key = new ProductionItemService.Key(100, 8600000001L);
        when(jdbc.queryForList(contains("u.order_item_id=c.item_id"), eq(String.class), eq(5L),
                eq(key.orderId()), eq(key.itemId()), eq(ID))).thenReturn(List.of(ID));

        assertThat(service.composition(5, key, line)).isEqualTo(ID);
        assertThat(service.composition(6, key, line)).isNull();
        assertThat(service.composition(5, new ProductionItemService.Key(100, 8600000002L), line)).isNull();
    }

    private JsonNode line(long product, long variant, String answer, String reference) {
        var line = json.createObjectNode().put("product_id", product).put("variant_id", variant);
        line.putObject("properties").put("Capa", answer).put("_ncf_image_7", reference);
        return line;
    }
}
