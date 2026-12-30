package br.com.nuvemcustomfields.cashback;

import br.com.nuvemcustomfields.entity.PaymentProviderType;
import java.math.BigDecimal;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.time.temporal.ChronoUnit;
import java.util.HashMap;
import java.util.HashSet;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.UUID;

/**
 * Subscription for one Cashback installation. The gateway receives a stable operation ID on retry.
 * The caller serializes commands and reconciliations for this subscription.
 */
final class CashbackSubscription {
    enum Plan { START, PRO, ESCALA }
    enum Term {
        MONTHLY(1), ANNUAL(12);
        private final int months;

        Term(int months) {
            this.months = months;
        }

        Instant endOfPeriod(Instant start) {
            return start.atOffset(ZoneOffset.UTC).plusMonths(months).toInstant();
        }
    }

    enum Status { NEW, TRIAL, EXPIRED, ACTIVE, PAYMENT_FAILED, NON_RENEWING, CANCELLED, REVERSED }
    enum Action { ENROLL, CHANGE_PLAN, RENEW, CANCEL, REFUND }
    enum Outcome { CONFIRMED, REJECTED }

    record Offer(Plan plan, Term term, BigDecimal amount, String currency) {
        Offer {
            Objects.requireNonNull(plan);
            Objects.requireNonNull(term);
            Objects.requireNonNull(amount);
            if (amount.signum() <= 0 || currency == null || !currency.matches("[A-Z]{3}")) {
                throw new IllegalArgumentException("Invalid offer");
            }
            amount = amount.stripTrailingZeros();
        }
    }

    record Consent(UUID id, UUID subscription, String operator, Offer offer, String termsVersion, Instant grantedAt,
                   boolean recurring) {
        Consent {
            Objects.requireNonNull(id);
            Objects.requireNonNull(subscription);
            Objects.requireNonNull(offer);
            Objects.requireNonNull(grantedAt);
            if (operator == null || operator.isBlank() || termsVersion == null || termsVersion.isBlank()) {
                throw new IllegalArgumentException("Consent requires operator and terms version");
            }
        }
    }

    record Command(UUID subscription, long installation, PaymentProviderType provider, UUID operation,
                   Action action, Offer offer, Consent consent, String payment, BigDecimal refundAmount,
                   BigDecimal minimumRefundTotal) {}

    /** For a confirmed refund, cumulativeRefundAmount is the provider's total reversed for that payment. */
    record Result(Command command, Outcome outcome, String payment, BigDecimal amount, String currency,
                  Instant occurredAt, BigDecimal cumulativeRefundAmount) {}

    record Reversal(UUID subscription, long installation, PaymentProviderType provider, String payment,
                    String currency, BigDecimal cumulativeAmount) {}

    interface Gateway {
        PaymentProviderType provider();

        /** Repeated operation IDs must be resolved without creating a second provider operation. */
        void submit(Command command);
    }

    private record Payment(Offer offer, BigDecimal reversed) {
        Payment reverseTo(BigDecimal total) {
            return new Payment(offer, total);
        }
    }

    private final UUID id;
    private final long installation;
    private final PaymentProviderType provider;
    private final Clock clock;
    private final Map<String, Payment> payments = new HashMap<>();
    private final Set<UUID> usedConsents = new HashSet<>();
    private Instant trialEnd;
    private Instant paidUntil;
    private Offer offer;
    private Consent consent;
    private String currentPayment;
    private Command pending;
    private boolean dispatched;
    private boolean nonRenewing;
    private boolean paymentFailed;
    private boolean reversed;

    CashbackSubscription(UUID id, long installation, String market, Clock clock) {
        this.id = Objects.requireNonNull(id);
        if (installation <= 0 || market == null || !market.matches("[A-Z]{2}")) {
            throw new IllegalArgumentException("Installation and market are required");
        }
        this.installation = installation;
        this.provider = market.equals("BR") ? PaymentProviderType.EFI : PaymentProviderType.CREEM;
        this.clock = Objects.requireNonNull(clock);
    }

    void startCardlessTrial() {
        require(pending == null && trialEnd == null && paidUntil == null && !nonRenewing);
        trialEnd = clock.instant().plus(14, ChronoUnit.DAYS);
    }

    void endCardlessTrial() {
        Instant now = clock.instant();
        require(trialEnd != null && now.isBefore(trialEnd) && paidUntil == null && pending == null);
        trialEnd = now;
    }

    Instant paidUntil() {
        return paidUntil;
    }

    Status status() {
        Instant now = clock.instant();
        if (nonRenewing) {
            return hasPaidAccess(now) ? Status.NON_RENEWING : Status.CANCELLED;
        }
        if (reversed) {
            return Status.REVERSED;
        }
        if (paymentFailed) {
            return Status.PAYMENT_FAILED;
        }
        if (paidUntil != null) {
            return hasPaidAccess(now) ? Status.ACTIVE : Status.EXPIRED;
        }
        if (trialEnd != null) {
            return now.isBefore(trialEnd) ? Status.TRIAL : Status.EXPIRED;
        }
        return Status.NEW;
    }

    boolean hasAccess() {
        Instant now = clock.instant();
        return hasPaidAccess(now) || (paidUntil == null && !nonRenewing
                && trialEnd != null && now.isBefore(trialEnd));
    }

    private boolean hasPaidAccess(Instant now) {
        return !reversed && paidUntil != null && now.isBefore(paidUntil);
    }

    Command enroll(Offer selected, Consent authorization) {
        require(paidUntil == null && !nonRenewing);
        validateConsent(selected, authorization);
        return prepareWithNewConsent(Action.ENROLL, selected, authorization);
    }

    Command changePlan(Offer selected, Consent authorization) {
        require(hasPaidAccess(clock.instant()) && !nonRenewing && !offer.equals(selected));
        validateConsent(selected, authorization);
        return prepareWithNewConsent(Action.CHANGE_PLAN, selected, authorization);
    }

    Command renew() {
        require(paidUntil != null && !clock.instant().isBefore(paidUntil)
                && !nonRenewing && !reversed && consent.recurring());
        return prepare(Action.RENEW, offer, consent, null, null, null);
    }

    Command cancel() {
        require(paidUntil != null && !nonRenewing);
        return prepare(Action.CANCEL, offer, null, null, null, null);
    }

    Command refund(String payment, BigDecimal amount) {
        Payment entry = payments.get(payment);
        require(entry != null && amount != null && amount.signum() > 0
                && entry.reversed().add(amount).compareTo(entry.offer().amount()) <= 0);
        return prepare(Action.REFUND, entry.offer(), null, payment, amount.stripTrailingZeros(),
                entry.reversed().add(amount));
    }

    private void validateConsent(Offer selected, Consent authorization) {
        require(authorization != null && id.equals(authorization.subscription())
                && authorization.offer().equals(selected) && !authorization.grantedAt().isAfter(clock.instant()));
    }

    private Command prepareWithNewConsent(Action action, Offer selected, Consent authorization) {
        require(!usedConsents.contains(authorization.id()));
        Command command = prepare(action, selected, authorization, null, null, null);
        usedConsents.add(authorization.id());
        return command;
    }

    private Command prepare(Action action, Offer selected, Consent authorization, String payment,
                            BigDecimal refund, BigDecimal minimumRefundTotal) {
        require(pending == null);
        pending = new Command(id, installation, provider, UUID.randomUUID(), action, selected, authorization,
                payment, refund, minimumRefundTotal);
        return pending;
    }

    boolean dispatch(boolean enabled, Gateway gateway) {
        if (!enabled) {
            return false;
        }
        require(pending != null && gateway.provider() == provider);
        // A transport error may mean the provider received the command. Keep its operation ID.
        dispatched = true;
        gateway.submit(pending);
        return true;
    }

    boolean reconcile(Result result) {
        if (!dispatched || pending == null || !pending.equals(result.command())) {
            return false;
        }
        require(result.outcome() != null && result.occurredAt() != null
                && !result.occurredAt().isAfter(clock.instant()));
        if (pending.consent() != null) {
            require(!result.occurredAt().isBefore(pending.consent().grantedAt()));
        }

        if (result.outcome() == Outcome.REJECTED) {
            if (pending.action() == Action.ENROLL || pending.action() == Action.RENEW) {
                paymentFailed = true;
            }
        } else {
            switch (pending.action()) {
                case ENROLL, CHANGE_PLAN, RENEW -> confirmPayment(result);
                case CANCEL -> nonRenewing = true;
                case REFUND -> {
                    require(pending.payment().equals(result.payment()));
                    validateAmount(result, pending.refundAmount());
                    BigDecimal total = result.cumulativeRefundAmount();
                    require(total != null && total.compareTo(pending.minimumRefundTotal()) >= 0);
                    applyReversal(pending.payment(), total);
                }
            }
        }
        clearPending();
        return true;
    }

    private void clearPending() {
        pending = null;
        dispatched = false;
    }

    private void confirmPayment(Result result) {
        validateAmount(result, pending.offer().amount());
        require(result.payment() != null && !result.payment().isBlank() && !payments.containsKey(result.payment()));
        if (pending.action() == Action.RENEW) {
            require(!result.occurredAt().isBefore(paidUntil));
        }
        offer = pending.offer();
        consent = pending.consent();
        currentPayment = result.payment();
        paidUntil = offer.term().endOfPeriod(result.occurredAt());
        payments.put(currentPayment, new Payment(offer, BigDecimal.ZERO));
        reversed = false;
        paymentFailed = false;
    }

    private void validateAmount(Result result, BigDecimal expected) {
        require(pending.offer().currency().equals(result.currency()) && result.amount() != null
                && expected.compareTo(result.amount()) == 0);
    }

    boolean reconcileReversal(Reversal reversal) {
        if (!id.equals(reversal.subscription()) || installation != reversal.installation()
                || provider != reversal.provider()) {
            return false;
        }
        Payment entry = payments.get(reversal.payment());
        if (entry == null || !entry.offer().currency().equals(reversal.currency())) {
            return false;
        }
        BigDecimal total = reversal.cumulativeAmount();
        if (!applyReversal(reversal.payment(), total)) {
            return false;
        }
        // A full reversal leaves nothing to refund. A partial total alone cannot identify an in-flight operation.
        if (pending != null && pending.action() == Action.REFUND && pending.payment().equals(reversal.payment())) {
            BigDecimal remaining = entry.offer().amount().subtract(total);
            if (remaining.signum() == 0 || (!dispatched && remaining.compareTo(pending.refundAmount()) < 0)) {
                clearPending();
            }
        }
        return true;
    }

    private boolean applyReversal(String payment, BigDecimal total) {
        Payment entry = payments.get(payment);
        require(total != null && total.signum() >= 0 && total.compareTo(entry.offer().amount()) <= 0);
        if (total.compareTo(entry.reversed()) <= 0) {
            return false;
        }
        payments.put(payment, entry.reverseTo(total));
        if (payment.equals(currentPayment) && total.compareTo(entry.offer().amount()) == 0) {
            reversed = true;
        }
        return true;
    }

    private static void require(boolean condition) {
        if (!condition) {
            throw new IllegalStateException("Invalid Cashback subscription operation");
        }
    }
}
