package br.com.nuvemcustomfields.controller;

import br.com.nuvemcustomfields.entity.*;
import br.com.nuvemcustomfields.payment.*;
import br.com.nuvemcustomfields.properties.FeatureAccessProperties;
import br.com.nuvemcustomfields.repository.*;
import br.com.nuvemcustomfields.service.*;
import jakarta.servlet.http.HttpSession;
import java.io.Serializable;
import java.math.BigDecimal;
import java.time.*;
import java.util.*;
import org.springframework.http.*;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Controller;
import org.springframework.transaction.support.TransactionTemplate;
import org.springframework.ui.Model;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.server.ResponseStatusException;
import org.springframework.web.servlet.mvc.support.RedirectAttributes;

@Controller
@RequestMapping("/admin/billing/pay/pix")
public class EfiPixCheckoutController {
    static final String CHECKOUT_FORM = "efiPixCheckout";
    private static final String ATTEMPT_CHANGED = "A tentativa de Pix agendado foi atualizada. Abra o checkout novamente.";

    record CheckoutForm(long storeId, UUID csrf, UUID attempt) implements Serializable {}

    private record Reservation(UUID requestId, LocalDate firstDebit, boolean fresh) {}
    private final StoreRepository stores;
    private final AdminStoreService admin;
    private final PaymentSubscriptionRepository subscriptions;
    private final EfiScheduledPixGateway gateway;
    private final EfiRecurringPixClient client;
    private final FeatureAccessProperties features;
    private final PaymentSubscriptionService billing;
    private final TransactionTemplate tx;
    private final JdbcTemplate db;

    public EfiPixCheckoutController(StoreRepository stores, AdminStoreService admin, PaymentSubscriptionRepository subscriptions,
            EfiScheduledPixGateway gateway, EfiRecurringPixClient client, FeatureAccessProperties features,
            PaymentSubscriptionService billing, TransactionTemplate tx, JdbcTemplate db) {
        this.stores=stores; this.admin=admin; this.subscriptions=subscriptions; this.gateway=gateway;
        this.client=client; this.features=features; this.billing=billing; this.tx=tx; this.db=db;
    }

    private BigDecimal price(Store store, PlanType plan) {
        if (!features.allowsScheduledPix(store))
            throw new ResponseStatusException(HttpStatus.FORBIDDEN);
        if (!gateway.configured() || !gateway.supports(store) || !plan.isBillable()
                || billing.provider(store).orElse(null) != PaymentProviderType.EFI
                || !billing.planAvailable(store, plan))
            throw new PaymentGatewayException("Pix agendado indisponível para esta loja.");
        var quote = billing.efiQuote(store,plan);
        if (quote.discounted() || quote.regularAmount().signum() <= 0)
            throw new PaymentGatewayException("O Pix agendado requer mensalidades de valor fixo.");
        return quote.regularAmount();
    }

    @GetMapping
    public String form(@RequestParam PlanType plan,HttpSession session,Model model,RedirectAttributes flash) {
        try {
            var store=admin.requireCurrentStore(session);
            model.addAttribute("amount",price(store,plan));
            model.addAttribute("banks",client.participants().required("participantes"));
            model.addAttribute("plan",plan);
            var subscription = subscriptions.findByStoreId(store.getStoreId());
            if (subscription.filter(s -> s.isAccessActive() || (s.getProvider() == PaymentProviderType.EFI_PIX
                    && "authorized".equalsIgnoreCase(s.getProviderStatus()))).isPresent()) {
                throw new PaymentGatewayException("Já existe uma assinatura ou autorização Pix ativa. Consulte o painel de cobrança.");
            }
            var pending = subscription.filter(s -> s.getProvider() == PaymentProviderType.EFI_PIX
                    && s.getStatus() == PaymentSubscriptionStatus.PENDING);
            var attempt = pending.map(s -> UUID.fromString(s.getExternalReference())).orElseGet(UUID::randomUUID);
            UUID csrf = UUID.randomUUID();
            session.setAttribute(CHECKOUT_FORM, new CheckoutForm(store.getStoreId(), csrf, attempt));
            model.addAttribute("token",csrf);
            model.addAttribute("hasPendingPix", pending.isPresent());
            return "admin/efi-pix";
        } catch (PaymentGatewayException e) {
            flash.addFlashAttribute("error",e.getMessage());
            return "redirect:/admin/billing/pay?plan="+plan.name();
        }
    }

    @PostMapping("/cancel")
    public String cancelPending(@RequestParam("token") UUID csrf, HttpSession session, RedirectAttributes flash) {
        var store = admin.requireCurrentStore(session);
        var form = requireCheckoutForm(store, session, csrf);
        try {
            boolean closed = billing.cancelPendingEfiPix(store.getStoreId(), form.attempt().toString());
            session.removeAttribute(CHECKOUT_FORM);
            if (closed) {
                flash.addFlashAttribute("message", "Tentativa de Pix agendado cancelada.");
            } else {
                flash.addFlashAttribute("error", "A autorização Pix já foi confirmada ou atualizada. Confira o status da assinatura.");
            }
        } catch (PaymentGatewayException ex) {
            flash.addFlashAttribute("error", ex.getMessage());
        }
        return "redirect:/admin/billing";
    }

    @PostMapping
    public String submit(@RequestParam PlanType plan,@RequestParam("token") UUID csrf,@RequestParam UUID bank,
            @RequestParam String cpf,@RequestParam BigDecimal amount,HttpSession session,RedirectAttributes flash) {
        var store=admin.requireCurrentStore(session);
        UUID sessionToken = requireCheckoutForm(store, session, csrf).attempt();
        if (!cpf.matches("[0-9]{11}")) throw new ResponseStatusException(HttpStatus.BAD_REQUEST);
        LocalDate today = LocalDate.now(EfiScheduledPixGateway.ZONE);
        LocalDate first = today.plusDays(1);
        try {
            if (price(store, plan).compareTo(amount) != 0) {
                throw new PaymentGatewayException("O preço mudou. Confira o valor antes de continuar.");
            }
            String expectedAttempt = sessionToken.toString();
            String initialFingerprint = fingerprint(sessionToken, bank, cpf);
            var existingPending = subscriptions.findByStoreId(store.getStoreId())
                    .filter(s -> s.getProvider()==PaymentProviderType.EFI_PIX
                            && s.getStatus()==PaymentSubscriptionStatus.PENDING && !s.isAccessActive());
            boolean needsFreshAttempt = false;
            if (existingPending.isPresent()) {
                var sub = existingPending.get();
                if (!expectedAttempt.equals(sub.getExternalReference()))
                    throw new PaymentGatewayException(ATTEMPT_CHANGED);
                var rows = sub.getPlan() == plan ? db.query(
                        "select first_debit from efi_pix_recurrences where request_id=? and payer_fingerprint=? and amount=? and environment=?",
                        (rs, i) -> rs.getDate(1).toLocalDate(),
                        expectedAttempt, initialFingerprint, amount, gateway.environment().name()) : List.<LocalDate>of();
                boolean reusable = !rows.isEmpty() && rows.getFirst().isAfter(today);
                if (!reusable) {
                    if (!billing.cancelPendingEfiPix(store.getStoreId(), expectedAttempt)) {
                        throw new PaymentGatewayException(ATTEMPT_CHANGED);
                    }
                    needsFreshAttempt = true;
                }
            }
            final boolean freshAttempt = needsFreshAttempt;
            UUID effectiveToken = freshAttempt ? UUID.randomUUID() : sessionToken;
            String fingerprint = fingerprint(effectiveToken, bank, cpf);
            Reservation reservation=tx.execute(ignored -> {
                var locked=stores.findActiveByStoreIdForUpdate(store.getStoreId()).orElseThrow();
                if (price(locked,plan).compareTo(amount)!=0) throw new PaymentGatewayException("O preço mudou. Confira o valor antes de continuar.");
                var sub=subscriptions.findByStoreId(store.getStoreId()).orElseGet(PaymentSubscription::new);
                String effectiveAttempt = effectiveToken.toString();
                boolean sameReference = effectiveAttempt.equals(sub.getExternalReference());
                boolean pendingPix = sub.getProvider() == PaymentProviderType.EFI_PIX
                        && sub.getStatus() == PaymentSubscriptionStatus.PENDING && !sub.isAccessActive();
                if ((pendingPix && !sameReference)
                        || (sameReference && sub.getProvider() == PaymentProviderType.EFI_PIX
                            && sub.getStatus() == PaymentSubscriptionStatus.CANCELED)) {
                    throw new PaymentGatewayException(ATTEMPT_CHANGED);
                }
                if (!freshAttempt && pendingPix && sub.getPlan() == plan) {
                    var rows=db.query("select first_debit from efi_pix_recurrences where request_id=? and payer_fingerprint=? and amount=? and environment=?",
                            (rs,i)->rs.getDate(1).toLocalDate(),effectiveAttempt,fingerprint,amount,gateway.environment().name());
                    if (!rows.isEmpty() && rows.getFirst().isAfter(today)) {
                        db.update("update efi_pix_recurrences set status='reenvio' where request_id=? and status='pendente'",effectiveToken.toString());
                        sub.setPendingStartedAt(Instant.now());
                        return new Reservation(effectiveToken, rows.getFirst(), false);
                    }
                    throw new PaymentGatewayException("A tentativa anterior expirou. Inicie novamente.");
                }
                if (sub.getId()!=null && (sub.isAccessActive() || sub.getStatus()!=PaymentSubscriptionStatus.CANCELED))
                    throw new PaymentGatewayException("Já existe uma assinatura ou tentativa de pagamento. Consulte o painel de cobrança.");
                db.update("insert into efi_pix_recurrences(request_id,store_id,plan_type,environment,amount,first_debit,debit_count,status,payer_fingerprint) values(?,?,?,?,?,?,?,?,?)",
                        effectiveToken.toString(),store.getStoreId(),plan.name(),gateway.environment().name(),amount,first,EfiRecurringPixClient.MONTHLY_DEBITS,"pendente",fingerprint);
                sub.setStoreId(store.getStoreId()); sub.setProvider(gateway.provider()); sub.setProviderEnvironment(gateway.environment());
                sub.setExternalReference(effectiveToken.toString()); sub.setProviderSubscriptionId(effectiveToken.toString());
                sub.setPayerName(null);
                sub.setProviderCheckoutId(null); sub.setProviderPriceId(null); sub.setNextPaymentAt(null);
                sub.setCancellationEffectiveAt(null); sub.setCancellationPending(false); sub.setCurrentPeriodEnd(null);
                sub.setLastPaymentId(null); sub.setLastPaymentStatus(null); sub.applyWinbackCoupon(null,null,null);
                sub.clearUpgrade(); sub.setUpgradePaymentPending(false); sub.clearRenewalFailure(); sub.setCurrentPeriodStart(null); sub.setProviderCustomerId(null);
                sub.setCancellationRequestedAt(null); sub.setCancellationReason(null); sub.setLastError(null);
                sub.setWebhookDowngradeAfter(null); sub.setWebhookDowngradeStatus(null); sub.setAnalyticsFirstPaymentId(null);
                sub.captureAnalytics();
                sub.setCheckoutUrl(null); sub.setGraceUntil(null); sub.setCountryCode("BR"); sub.setCurrency("BRL");
                sub.setAmountValue(amount); sub.setPlan(plan); sub.setPendingStartedAt(Instant.now());
                sub.setStatus(PaymentSubscriptionStatus.PENDING); sub.setProviderStatus("pendente");
                subscriptions.saveAndFlush(sub);
                return new Reservation(effectiveToken, first, true);
            });
            EfiRecurringPixClient.Consent consent;
            try {
                consent=client.start(store.getStoreId(),reservation.requestId(),cpf,bank.toString(),amount,reservation.firstDebit());
            } catch (EfiRecurringPixClient.RequestRejected rejected) {
                if (reservation.fresh()) tx.executeWithoutResult(ignored -> {
                    stores.findActiveByStoreIdForUpdate(store.getStoreId());
                    subscriptions.findByStoreId(store.getStoreId()).filter(s -> reservation.requestId().toString().equals(s.getExternalReference())
                            && s.getStatus()==PaymentSubscriptionStatus.PENDING).ifPresent(s -> {
                        int closed=db.update("update efi_pix_recurrences set status='rejeitada' where request_id=? and status='pendente' and payment_id is null",reservation.requestId().toString());
                        if (closed==1) {
                            s.setStatus(PaymentSubscriptionStatus.CANCELED); s.setProviderStatus("rejeitada");
                            s.setProviderSubscriptionId(null);
                        }
                    });
                });
                throw rejected;
            }
            db.update("update efi_pix_recurrences set payment_id=? where request_id=?",consent.paymentId(),reservation.requestId().toString());
            session.removeAttribute(CHECKOUT_FORM);
            return "redirect:"+consent.redirect().toASCIIString();
        } catch (PaymentGatewayException e) {
            flash.addFlashAttribute("error",e.getMessage());
            return "redirect:/admin/billing";
        }
    }

    private CheckoutForm requireCheckoutForm(Store store, HttpSession session, UUID csrf) {
        if (!features.allowsScheduledPix(store)
                || !(session.getAttribute(CHECKOUT_FORM) instanceof CheckoutForm form)
                || form.storeId() != store.getStoreId() || !form.csrf().equals(csrf)) {
            throw new ResponseStatusException(HttpStatus.FORBIDDEN);
        }
        return form;
    }

    private static String fingerprint(UUID token,UUID bank,String cpf) {
        try {
            return HexFormat.of().formatHex(java.security.MessageDigest.getInstance("SHA-256")
                    .digest((token+"|"+bank+"|"+cpf).getBytes(java.nio.charset.StandardCharsets.UTF_8)));
        } catch (java.security.NoSuchAlgorithmException ex) { throw new IllegalStateException(ex); }
    }
}
