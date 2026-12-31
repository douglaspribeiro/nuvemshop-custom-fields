package br.com.nuvemcustomfields.cashback;

import br.com.nuvemcustomfields.cashback.CashbackOrderQueue.Credential;
import br.com.nuvemcustomfields.cashback.CashbackOrderQueue.Failure;
import br.com.nuvemcustomfields.cashback.CashbackWebhookProvisions.Provision;
import com.fasterxml.jackson.annotation.JsonIgnoreProperties;
import java.time.Clock;
import java.time.Instant;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Set;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.http.converter.HttpMessageConversionException;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.web.client.RestClient;
import org.springframework.web.client.RestClientException;
import org.springframework.web.client.RestClientResponseException;

final class CashbackWebhookProvisioner {
    static final List<String> ORDER_EVENTS = List.of("order/created", "order/paid", "order/updated", "order/cancelled");
    // app/uninstalled revoga instalação e entitlement; chega na mesma rota
    // assinada dos pedidos e é tratado à parte no controller.
    static final List<String> EVENTS = List.of("order/created", "order/paid", "order/updated",
            "order/cancelled", "app/uninstalled");
    private static final String WEBHOOKS = "https://api.nuvemshop.com.br/2025-03/{store}/webhooks";
    private static final int PAGE_SIZE = 100;
    private static final int MAX_PAGES = 5;
    private static final int MAX_REMOVALS = 12;
    private final CashbackWebhookProvisions provisions;
    private final CashbackOAuth oauth;
    private final RestClient api;
    private final Clock clock;

    CashbackWebhookProvisioner(CashbackWebhookProvisions provisions, CashbackOAuth oauth, RestClient api, Clock clock) {
        this.provisions = provisions;
        this.oauth = oauth;
        this.api = api;
        this.clock = clock;
    }

    @Scheduled(fixedDelay = 2000, initialDelay = 1000)
    public void provisionNext() {
        provisions.claim().ifPresent(this::provision);
    }

    private void provision(Provision work) {
        var credential = provisions.credential(work);
        if (credential.isEmpty()) {
            return;
        }
        var access = credential.get();
        Instant resume = access.pauseUntil(clock.instant());
        if (resume != null) {
            provisions.defer(work, resume);
            return;
        }
        if (!CashbackOrderQueue.canReadOrders(access.scopes())) {
            provisions.finish(work, new Failure("MISSING_ORDER_SCOPE", false, null));
            return;
        }
        String token;
        try {
            token = oauth.orderCredential(work.store(), access.ciphertext());
        } catch (IllegalStateException ex) {
            provisions.finish(work, new Failure("TOKEN_UNAVAILABLE", false, null));
            return;
        }
        try {
            reconcile(work, access, token);
        } catch (InstallationPaused ex) {
            provisions.defer(work, ex.resume);
            return;
        } catch (RetiredGeneration ignored) {
            return;
        } catch (RestClientResponseException ex) {
            int status = ex.getStatusCode().value();
            if (status == 429) {
                provisions.finish(work, new Failure("RATE_LIMIT", true,
                        NuvemshopCashbackOrders.providerDelay(clock.instant(), ex.getResponseHeaders())));
            } else {
                boolean retry = status == 404 || status == 408 || status == 409 || status >= 500;
                provisions.finish(work, new Failure(retry ? "WEBHOOK_UNAVAILABLE" : "WEBHOOK_REJECTED", retry, null));
            }
            return;
        } catch (RestClientException ex) {
            provisions.finish(work, new Failure("WEBHOOK_UNAVAILABLE", true, null));
            return;
        } catch (IllegalArgumentException | HttpMessageConversionException ex) {
            provisions.finish(work, new Failure("WEBHOOK_INCOMPLETE", true, null));
            return;
        }
        provisions.finish(work, null);
    }

    private void reconcile(Provision work, Credential credential, String token) {
        List<Subscription> existing = list(work, credential, token);
        Set<String> prior = Set.copyOf(provisions.previousRoutes(work));
        var current = new LinkedHashMap<String, Long>();
        var removals = new ArrayList<Long>();
        for (var subscription : existing) {
            if (!EVENTS.contains(subscription.event())) {
                continue;
            }
            if (work.callback().equals(subscription.url())) {
                if (current.putIfAbsent(subscription.event(), subscription.id()) != null) {
                    removals.add(subscription.id());
                }
            } else if (prior.contains(subscription.url())) {
                removals.add(subscription.id());
            }
        }
        for (String event : EVENTS) {
            if (!current.containsKey(event)) {
                requireCurrent(work, credential);
                var created = api.post().uri(WEBHOOKS, work.store()).header("Authentication", "bearer " + token)
                        .body(new SubscriptionRequest(event, work.callback()))
                        .retrieve().onStatus(status -> status.is3xxRedirection(), (request, response) -> {
                            throw new IllegalArgumentException("Redirecionamento ao criar inscrição");
                        }).body(Subscription.class);
                if (created == null || created.id() == null || created.id() <= 0
                        || !event.equals(created.event()) || !work.callback().equals(created.url())) {
                    throw new IllegalArgumentException("Inscrição sem confirmação");
                }
            }
        }
        for (long id : removals.stream().limit(MAX_REMOVALS).toList()) {
            requireCurrent(work, credential);
            api.delete().uri(WEBHOOKS + "/{id}", work.store(), id).header("Authentication", "bearer " + token)
                    .retrieve().onStatus(status -> status.value() == HttpStatus.NOT_FOUND.value(), (request, response) -> {})
                    .onStatus(status -> status.is3xxRedirection(), (request, response) -> {
                        throw new IllegalArgumentException("Redirecionamento ao remover inscrição");
                    }).toBodilessEntity();
        }
        if (removals.size() > MAX_REMOVALS) {
            throw new IllegalArgumentException("Inscrições antigas restantes");
        }
    }

    private List<Subscription> list(Provision work, Credential credential, String token) {
        var unique = new LinkedHashMap<Long, Subscription>();
        for (int page = 1; page <= MAX_PAGES; page++) {
            requireCurrent(work, credential);
            var response = api.get().uri(WEBHOOKS + "?page={page}&per_page={pageSize}", work.store(), page, PAGE_SIZE)
                    .header("Authentication", "bearer " + token).retrieve()
                    .onStatus(status -> status.is3xxRedirection(), (request, upstream) -> {
                        throw new IllegalArgumentException("Redirecionamento ao listar inscrições");
                    }).toEntity(Subscription[].class);
            var subscriptions = response.getBody();
            if (subscriptions == null) {
                throw new IllegalArgumentException("Lista de inscrições indisponível");
            }
            for (var entry : subscriptions) {
                if (entry == null || entry.id() == null || entry.id() <= 0 || entry.event() == null || entry.url() == null) {
                    throw new IllegalArgumentException("Inscrição inválida");
                }
                var earlier = unique.putIfAbsent(entry.id(), entry);
                if (earlier != null && !earlier.equals(entry)) {
                    throw new IllegalArgumentException("Lista de inscrições divergente");
                }
            }
            boolean hasNext = response.getHeaders().getOrEmpty(HttpHeaders.LINK).stream()
                    .anyMatch(value -> value.contains("rel=\"next\""));
            if (subscriptions.length < PAGE_SIZE && !hasNext) {
                return List.copyOf(unique.values());
            }
        }
        throw new IllegalArgumentException("Lista de inscrições incompleta");
    }

    private void requireCurrent(Provision work, Credential credential) {
        var current = provisions.credential(work).filter(value -> value.ciphertext().equals(credential.ciphertext())
                && value.scopes().equals(credential.scopes()));
        if (current.isEmpty()) {
            throw new RetiredGeneration();
        }
        Instant resume = current.get().pauseUntil(clock.instant());
        if (resume != null) {
            throw new InstallationPaused(resume);
        }
    }

    @JsonIgnoreProperties(ignoreUnknown = true)
    private record Subscription(Long id, String event, String url) {}
    private record SubscriptionRequest(String event, String url) {}
    private static final class RetiredGeneration extends RuntimeException {}
    private static final class InstallationPaused extends RuntimeException {
        private final Instant resume;

        private InstallationPaused(Instant resume) {
            this.resume = resume;
        }
    }
}
