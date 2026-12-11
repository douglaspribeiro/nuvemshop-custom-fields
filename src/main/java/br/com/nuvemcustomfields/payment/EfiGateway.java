package br.com.nuvemcustomfields.payment;

import br.com.efi.efisdk.EfiPay;
import br.com.nuvemcustomfields.entity.PaymentProviderType;
import br.com.nuvemcustomfields.entity.PaymentEnvironment;
import br.com.nuvemcustomfields.entity.PaymentCatalogPrice;
import br.com.nuvemcustomfields.entity.PlanType;
import br.com.nuvemcustomfields.entity.Store;
import br.com.nuvemcustomfields.properties.EfiProperties;
import br.com.nuvemcustomfields.repository.PaymentCatalogPriceRepository;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.springframework.stereotype.Component;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.time.ZoneId;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;

@Component
public class EfiGateway implements PaymentGateway {
    private final EfiProperties properties;
    private final ObjectMapper mapper;
    private final PaymentCatalogPriceRepository catalog;

    public EfiGateway(EfiProperties properties, ObjectMapper mapper, PaymentCatalogPriceRepository catalog) {
        this.properties = properties;
        this.mapper = mapper;
        this.catalog = catalog;
    }

    @Override public PaymentProviderType provider() { return PaymentProviderType.EFI; }
    @Override public PaymentEnvironment environment() { return properties.sandbox() ? PaymentEnvironment.SANDBOX : PaymentEnvironment.PRODUCTION; }
    @Override public boolean configured() {
        return properties.credentialsConfigured()
                && (properties.configured() || (catalog(PlanType.PREMIUM).isPresent() && catalog(PlanType.PREMIUM_PLUS).isPresent()));
    }
    @Override public boolean supports(Store store) {
        return store != null && "BR".equalsIgnoreCase(store.getStoreCountryCode())
                && (store.getStoreCurrency() == null || "BRL".equalsIgnoreCase(store.getStoreCurrency()));
    }
    @Override public BigDecimal amount(PlanType plan) { return catalog(plan).map(PaymentCatalogPrice::getAmountValue).orElseGet(() -> properties.amount(plan)); }
    public String payeeCode() { return properties.payeeCode(); }
    public boolean sandbox() { return properties.sandbox(); }
    public List<EfiPlan> listPlans(int offset) {
        if (offset < 0) throw new IllegalArgumentException("Página inválida.");
        // A consulta também funciona antes de configurar os IDs no catálogo local.
        JsonNode data = callApi("listPlans", Map.of("limit", "50", "offset", Integer.toString(offset)), Map.of()).path("data");
        if (!data.isArray()) throw new PaymentGatewayException("Resposta inválida ao consultar planos da Efí.");
        var plans = new java.util.ArrayList<EfiPlan>();
        for (JsonNode plan : data) {
            plans.add(new EfiPlan(required(plan, "plan_id"), required(plan, "name"),
                    plan.path("interval").asInt(), plan.path("repeats").isNull() || plan.path("repeats").isMissingNode()
                    ? null : plan.path("repeats").asInt(), plan.path("created_at").asText("")));
        }
        return List.copyOf(plans);
    }
    public String planId(PlanType plan) { return catalog(plan).map(PaymentCatalogPrice::getProviderPriceId).orElseGet(() -> properties.planId(plan)); }
    @Override public String priceId(Store store, PlanType plan) { return planId(plan); }
    @Override public boolean planAvailable(Store store, PlanType plan) {
        String id = plan == null || !plan.isBillable() ? null : planId(plan);
        return PaymentGateway.super.planAvailable(store, plan) && id != null && id.matches("\\d+");
    }
    @Override public void changeSubscriptionPlan(String subscriptionId, Store store, PlanType plan) {
        if (!planAvailable(store, plan)) throw new IllegalArgumentException("Plano ainda não disponível para assinatura.");
        changeSubscriptionPlan(subscriptionId, planId(plan), plan.getDisplayName(), amount(plan));
    }

    public void changeSubscriptionPlan(String subscriptionId, String planId, String name, BigDecimal amount) {
        JsonNode data = call("updateSubscription", Map.of("id", subscriptionId), Map.of(
                "plan_id", Long.parseLong(planId),
                "items", List.of(Map.of("name", "Campos Personalizados - " + name,
                        "value", amount.movePointRight(2).longValueExact(), "amount", 1)))).path("data");
        if (!subscriptionId.equals(required(data, "subscription_id")))
            throw new PaymentGatewayException("A Efí não confirmou a assinatura alterada.");
    }

    // A Efí usa checkout transparente; esta operação é feita pelo formulário do app.
    @Override public GatewayCheckout createCheckout(Store store, PlanType plan, String reference, String returnUrl) {
        throw new UnsupportedOperationException("Use o formulário de pagamento Efí.");
    }

    public String createSubscription(PlanType plan, String reference, String notificationUrl) {
        return createSubscription(plan, reference, notificationUrl, amount(plan));
    }

    public String createSubscription(PlanType plan, String reference, String notificationUrl, BigDecimal initialAmount) {
        long cents = initialAmount.movePointRight(2).longValueExact();
        if (cents <= 0) throw new IllegalArgumentException("Valor da assinatura inválido.");
        Map<String, Object> body = Map.of(
                "items", List.of(Map.of("name", "Campos Personalizados - " + plan.getDisplayName(),
                        "value", cents, "amount", 1)),
                "metadata", Map.of("custom_id", reference, "notification_url", notificationUrl));
        JsonNode data = call("createSubscription", Map.of("id", planId(plan)), body).path("data");
        return required(data, "subscription_id");
    }

    public void updateRecurringAmount(String subscriptionId, PlanType plan, BigDecimal regularAmount) {
        long cents = regularAmount.movePointRight(2).longValueExact();
        if (cents <= 0) throw new IllegalArgumentException("Valor recorrente inválido.");
        JsonNode data = call("updateSubscription", Map.of("id", subscriptionId), Map.of("items", List.of(
                Map.of("name", "Campos Personalizados - " + plan.getDisplayName(), "value", cents, "amount", 1))))
                .path("data");
        if (!subscriptionId.equals(required(data, "subscription_id")) || data.path("value").asLong(-1) != cents)
            throw new PaymentGatewayException("A Efí não confirmou a restauração do valor recorrente.");
    }

    public JsonNode pay(String subscriptionId, EfiPayer payer, String paymentToken, String storeName) {
        Map<String, Object> card = cardPayment(payer, paymentToken, storeName);
        return call("defineSubscriptionPayMethod", Map.of("id", subscriptionId),
                Map.of("payment", Map.of("credit_card", card))).path("data");
    }

    @Override public GatewaySubscription getSubscription(String id) {
        JsonNode data = detail(id);
        String date = data.path("next_execution").asText("");
        return new GatewaySubscription(required(data, "subscription_id"),
                data.path("plan").path("plan_id").asText(), data.path("custom_id").asText(null),
                data.path("status").asText(), "BRL",
                BigDecimal.valueOf(data.path("value").asLong(), 2),
                date.isBlank() || "null".equals(date) ? null
                        : LocalDate.parse(date.substring(0, 10)).atStartOfDay(ZoneId.of("America/Sao_Paulo")).toInstant());
    }

    @Override public Optional<GatewayInvoice> getLatestInvoice(String subscriptionId) {
        JsonNode history = detail(subscriptionId).path("history");
        if (!history.isArray() || history.isEmpty()) return Optional.empty();
        for (int index = history.size() - 1; index >= 0; index--) {
            JsonNode entry = history.get(index);
            String chargeId = entry.path("charge_id").asText("");
            if (!chargeId.isBlank() && !"null".equals(chargeId)) {
                return Optional.of(getCharge(subscriptionId, chargeId));
            }
        }
        return Optional.empty();
    }

    public Optional<GatewayInvoice> getFirstInvoice(String subscriptionId) {
        JsonNode history = detail(subscriptionId).path("history");
        if (!history.isArray()) return Optional.empty();
        for (JsonNode entry : history) {
            String chargeId = entry.path("charge_id").asText("");
            if (!chargeId.isBlank() && !"null".equals(chargeId)) return Optional.of(getCharge(subscriptionId, chargeId));
        }
        return Optional.empty();
    }

    public GatewayInvoice getCharge(String subscriptionId, String chargeId) {
        JsonNode charge = call("detailCharge", Map.of("id", chargeId), Map.of()).path("data");
        return new GatewayInvoice(chargeId, subscriptionId, chargeId, required(charge, "status"));
    }

    public void cancelCharge(String chargeId) {
        call("cancelCharge", Map.of("id", chargeId), Map.of());
    }

    @Override public GatewayInvoice getInvoice(String invoiceId) {
        throw new UnsupportedOperationException("Concilie a assinatura Efí pelo ID da assinatura.");
    }

    @Override public java.util.List<JsonNode> financialHistory(String subscriptionId) {
        var result=new java.util.ArrayList<JsonNode>();
        var seen=new java.util.HashSet<String>();
        for(JsonNode entry:detail(subscriptionId).path("history")) {
            String chargeId=entry.path("charge_id").asText("");
            if(chargeId.matches("[0-9]+") && seen.add(chargeId))
                result.add(call("detailCharge",Map.of("id",chargeId),Map.of()).path("data"));
        }
        return result;
    }

    @Override public void cancel(String subscriptionId) {
        call("cancelSubscription", Map.of("id", subscriptionId), Map.of());
    }

    @Override public void cancelCheckout(String checkoutResourceId) {
        throw new UnsupportedOperationException("Plano Efí compartilhado não pode ser cancelado individualmente.");
    }

    @Override public GatewayNotification verifyNotification(String body, String signature, String requestId, String dataId) {
        throw new UnsupportedOperationException("A notificação Efí usa token consultado na API.");
    }

    public JsonNode notification(String token) {
        return call("getNotification", Map.of("token", token), Map.of()).path("data");
    }

    public JsonNode chargeDetail(String id) {
        return call("detailCharge", Map.of("id", id), Map.of()).path("data");
    }

    public JsonNode subscriptionDetail(String id) { return detail(id); }

    public String createUpgradeCharge(BigDecimal amount, String reference, String notificationUrl, String description) {
        long cents = amount.movePointRight(2).longValueExact();
        if (cents <= 0) throw new IllegalArgumentException("Valor do ajuste inválido.");
        return required(call("createCharge", Map.of(), Map.of(
                "items", List.of(Map.of("name", description, "value", cents, "amount", 1)),
                "metadata", Map.of("custom_id", reference, "notification_url", notificationUrl))).path("data"), "charge_id");
    }

    public void payUpgradeCharge(String chargeId, EfiPayer payer, String token, String storeName) {
        Map<String, Object> card = cardPayment(payer, token, storeName);
        card.put("installments", 1);
        call("definePayMethod", Map.of("id", chargeId), Map.of("payment", Map.of("credit_card", card)));
    }

    private static Map<String, Object> cardPayment(EfiPayer payer, String token, String storeName) {
        Map<String, Object> customer = Map.of("name", payer.name(), "cpf", payer.cpf(), "email", payer.email(),
                "phone_number", payer.phone(), "birth", payer.birth());
        Map<String, Object> card = new HashMap<>(Map.of("customer", customer, "payment_token", token));
        if (storeName != null) {
            String message = storeName.replaceAll("(?U)[\\s\\p{Cntrl}]+", " ").strip();
            if (!message.isEmpty()) {
                int end = message.offsetByCodePoints(0, Math.min(100, message.codePointCount(0, message.length())));
                card.put("message", message.substring(0, end).stripTrailing());
            }
        }
        return card;
    }

    public JsonNode findUpgradeCharges(String reference) {
        return call("listCharges", Map.of("custom_id",reference,"limit","2"),Map.of()).path("data");
    }

    private Optional<PaymentCatalogPrice> catalog(PlanType plan) {
        return catalog.findByProviderAndEnvironmentAndCountryCodeIgnoreCaseAndPlan(
                        PaymentProviderType.EFI, environment(), "BR", plan)
                .filter(PaymentCatalogPrice::isEnabled)
                .filter(PaymentCatalogPrice::isRecurring)
                .filter(PaymentCatalogPrice::isValidated)
                .filter(price -> price.getProviderPriceId() != null && !price.getProviderPriceId().isBlank());
    }

    private JsonNode detail(String id) {
        return call("detailSubscription", Map.of("id", id), Map.of()).path("data");
    }

    private JsonNode call(String method, Map<String, String> params, Map<String, Object> body) {
        if (!configured()) throw new PaymentGatewayException("Efí não configurada.");
        return callApi(method, params, body);
    }

    private JsonNode callApi(String method, Map<String, String> params, Map<String, Object> body) {
        if (!properties.credentialsConfigured()) throw new PaymentGatewayException("Configure as credenciais da Efí para consultar os planos.");
        try {
            Map<String, Object> options = Map.of("client_id", properties.clientId(),
                    "client_secret", properties.clientSecret(), "sandbox", properties.sandbox());
            EfiPay api = new EfiPay(options);
            Map<String, Object> result = api.call(method, new HashMap<>(params), body);
            return mapper.valueToTree(result);
        } catch (Exception ex) {
            // A resposta do provedor pode conter dados sensíveis. Não a exiba ao lojista nem em logs.
            throw new PaymentGatewayException("Não foi possível concluir a operação na Efí. Tente novamente ou contate o suporte.", ex);
        }
    }

    private static String required(JsonNode node, String field) {
        String value = node.path(field).asText("");
        if (value.isBlank()) throw new PaymentGatewayException("Resposta da Efí sem " + field + ".");
        return value;
    }

    public record EfiPayer(String name, String cpf, String email, String phone, String birth) {}
    public record EfiPlan(String id, String name, int interval, Integer repeats, String createdAt) {}
}
