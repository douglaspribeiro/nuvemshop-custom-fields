package br.com.nuvemcustomfields.service;

import br.com.nuvemcustomfields.dto.DashboardSummary;
import br.com.nuvemcustomfields.dto.PersonalizedOrderSummary;
import br.com.nuvemcustomfields.entity.Store;
import br.com.nuvemcustomfields.repository.PersonalizationFieldRepository;
import br.com.nuvemcustomfields.repository.PersonalizationRuleRepository;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.JsonNodeFactory;
import org.springframework.stereotype.Service;
import org.springframework.web.client.RestClientException;

import java.util.ArrayList;
import java.util.List;
import java.util.function.Supplier;

@Service
public class ReportService {
    @org.springframework.beans.factory.annotation.Autowired
    private OrderPersonalizationCatalog personalizationCatalog;
    @org.springframework.beans.factory.annotation.Autowired
    private BuyerUploadOrders uploadOrders;
    @org.springframework.beans.factory.annotation.Autowired
    private org.springframework.jdbc.core.JdbcTemplate jdbc;

    private final PersonalizationRuleRepository ruleRepository;
    private final PersonalizationFieldRepository fieldRepository;
    private final NuvemshopApiClient apiClient;

    public ReportService(
            PersonalizationRuleRepository ruleRepository,
            PersonalizationFieldRepository fieldRepository,
            NuvemshopApiClient apiClient
    ) {
        this.ruleRepository = ruleRepository;
        this.fieldRepository = fieldRepository;
        this.apiClient = apiClient;
    }

    public DashboardSummary dashboard(Store store) {
        return dashboard(store, "");
    }

    public DashboardSummary dashboard(Store store, String number) {
        return dashboard(store, number, () -> number.isEmpty() ? apiClient.listRecentOrders(store) : apiClient.ordersByNumber(store, number));
    }

    public DashboardSummary dashboardForOrders(Store store, List<Long> orderIds) {
        return dashboard(store, "", () -> {
            var orders = JsonNodeFactory.instance.arrayNode();
            for (long orderId : orderIds.stream().distinct().toList()) {
                JsonNode order = apiClient.getOrder(store, orderId);
                if (order == null || !order.isObject() || order.path("id").asLong() != orderId) return null;
                orders.add(order);
            }
            return orders;
        });
    }

    private DashboardSummary dashboard(Store store, String number, Supplier<JsonNode> loadOrders) {
        long fields = ruleRepository.findByStoreIdOrderByProductNameAsc(store.getStoreId()).stream()
                .mapToLong(rule -> fieldRepository.countByRuleId(rule.getId()))
                .sum();
        if (!hasScope(store, "read_orders")) {
            return new DashboardSummary(
                    ruleRepository.countByStoreId(store.getStoreId()),
                    fields,
                    false,
                    // Texto vive em admin.dashboard.orders.unavailable: precisa seguir o idioma da loja.
                    null,
                    List.of()
            );
        }
        try {
            if (!number.isEmpty() && !number.matches("[0-9]{1,20}")) {
                return new DashboardSummary(ruleRepository.countByStoreId(store.getStoreId()), fields,
                        false, "invalid_number", List.of());
            }
            JsonNode orders = loadOrders.get();
            if (orders == null || !orders.isArray()) {
                return unavailable(store, fields);
            }
            return new DashboardSummary(ruleRepository.countByStoreId(store.getStoreId()), fields,
                    true, null, personalizedOrders(store, orders, true));
        } catch (RestClientException | OrderPersonalizationCatalog.Unavailable ex) {
            return unavailable(store, fields);
        }
    }

    public DashboardSummary dashboardSummary(Store store, boolean ordersAvailable, String unavailableReason,
                                             List<PersonalizedOrderSummary> orders) {
        long fields = ruleRepository.findByStoreIdOrderByProductNameAsc(store.getStoreId()).stream()
                .mapToLong(rule -> fieldRepository.countByRuleId(rule.getId()))
                .sum();
        return new DashboardSummary(ruleRepository.countByStoreId(store.getStoreId()), fields,
                ordersAvailable, unavailableReason, orders == null ? List.of() : orders);
    }

    private DashboardSummary unavailable(Store store, long fields) {
        return new DashboardSummary(ruleRepository.countByStoreId(store.getStoreId()), fields,
                false, "load_failed", List.of());
    }

    List<PersonalizedOrderSummary> personalizedOrders(Store store, JsonNode orders, boolean reconcile) {
        List<PersonalizedOrderSummary> result = new ArrayList<>();
        var personalization = personalizationCatalog == null ? new OrderPersonalization(fieldRepository.findWithRuleByStoreId(store.getStoreId()))
                    : personalizationCatalog.forStore(store.getStoreId());
        for (JsonNode order : orders) {
            if(reconcile && uploadOrders!=null) {
                try {uploadOrders.process(store.getStoreId(),order);}
                catch(RuntimeException error) {org.slf4j.LoggerFactory.getLogger(getClass()).warn("buyer.order.reconcile.failed store_id={} order_id={} type={}",store.getStoreId(),order.path("id").asLong(),error.getClass().getSimpleName());}
            }
            List<PersonalizedOrderSummary.Item> items = new ArrayList<>();
            JsonNode products = order.path("products");
            if (!products.isArray()) {
                continue;
            }
            for (int index = 0; index < products.size(); index++) {
                JsonNode product = products.get(index);
                List<String> properties = personalization.productProperties(product);
                if (!properties.isEmpty()) {
                    var uploadIds=uploadOrders!=null ? uploadOrders.fileIds(store.getStoreId(),product) : java.util.regex.Pattern.compile("NCF-FILE:([a-f0-9-]{36})")
                            .matcher(product.path("properties").toString()).results().map(match->match.group(1)).distinct().toList();
                    items.add(new PersonalizedOrderSummary.Item(index + 1,
                            product.path("product_id").asText(),
                            product.path("name").asText("").strip(),
                            orderItemImageUrl(product),
                            product.path("quantity").asInt(), properties,
                            uploadIds, fieldGroups(store.getStoreId(),properties,uploadIds,reconcile ? null : order.path("id").asLong(),product.path("id").asLong())));
                }
            }
            if (!items.isEmpty()) {
                result.add(new PersonalizedOrderSummary(
                        order.path("id").asLong(),
                        order.path("number").asText(order.path("id").asText()),
                        order.path("created_at").asText(""),
                        items
                ));
            }
        }
        return result;
    }

    private List<PersonalizedOrderSummary.Property> fieldGroups(long storeId,List<String> properties,List<String> ids,Long orderId,long itemId) {
        var result=new ArrayList<PersonalizedOrderSummary.Property>();
        for(var property:properties) {
            var parts=property.split(": ",2);
            result.add(new PersonalizedOrderSummary.Property(parts[0],parts.length>1?parts[1]:"",List.of()));
        }
        if(jdbc==null || ids.isEmpty())return result;
        var placeholders=String.join(",",java.util.Collections.nCopies(ids.size(),"?"));
        var args=new ArrayList<Object>();args.add(storeId);args.addAll(ids);
        String orderFilter = "";
        if (orderId != null) {
            orderFilter = " and u.order_id=? and u.order_item_id=? and u.expires_at>current_timestamp";
            args.add(orderId);
            args.add(itemId);
        }
        var rows=jdbc.queryForList("select u.id,u.field_id,u.original_name,f.label from buyer_uploads u left join personalization_fields f on f.id=u.field_id where u.store_id=? and u.id in ("+placeholders+") and u.state='ORDERED'"+orderFilter+" order by u.created_at,u.id",args.toArray());
        var grouped=new java.util.LinkedHashMap<String,List<PersonalizedOrderSummary.Upload>>();
        for(var row:rows) {
            String label=java.util.Objects.toString(row.get("label"),"Arquivos");
            grouped.computeIfAbsent(label,key->new ArrayList<>()).add(new PersonalizedOrderSummary.Upload((String)row.get("id"),java.util.Objects.toString(row.get("original_name"),"Arquivo")));
        }
        for(var group:grouped.entrySet()) {
            int index=-1;
            for(int n=0;n<result.size();n++)if(result.get(n).label().equals(group.getKey())){index=n;break;}
            var property=new PersonalizedOrderSummary.Property(group.getKey(),"",List.copyOf(group.getValue()));
            if(index>=0)result.set(index,property);else result.add(property);
        }
        return result;
    }

    private static String orderItemImageUrl(JsonNode product) {
        String src = product.path("image").path("src").asText("").strip();
        if (src.startsWith("//")) {
            return "https:" + src;
        }
        if (src.startsWith("http://")) {
            return "https://" + src.substring("http://".length());
        }
        return src.startsWith("https://") ? src : null;
    }

    private boolean hasScope(Store store, String requiredScope) {
        if (store.getScope() == null || store.getScope().isBlank()) {
            return false;
        }
        for (String scope : store.getScope().split(",")) {
            if (requiredScope.equals(scope.strip())) {
                return true;
            }
        }
        return false;
    }
}
