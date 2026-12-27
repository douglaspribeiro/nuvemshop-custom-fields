package br.com.nuvemcustomfields.cashback;

import static br.com.nuvemcustomfields.cashback.CashbackSubscription.*;
import static org.assertj.core.api.Assertions.*;

import br.com.nuvemcustomfields.entity.PaymentProviderType;
import java.math.BigDecimal;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneId;
import java.time.ZoneOffset;
import java.util.HashMap;
import java.util.Map;
import java.util.UUID;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;

class CashbackSubscriptionTest {
    @ParameterizedTest
    @CsvSource({"BR,EFI,BRL", "MX,CREEM,MXN", "AR,CREEM,USD"})
    void trialExpiresWithoutGatewayAndOnlyVoluntaryConsentCanOpenCheckout(String country, PaymentProviderType type,
            String currency) {
        var fixture = new Fixture(country, type, currency);
        var sub = fixture.sub;
        sub.startCardlessTrial();
        assertThat(sub.status()).isEqualTo(Status.TRIAL);
        assertThat(sub.hasAccess()).isTrue();
        assertThatThrownBy(sub::startCardlessTrial).isInstanceOf(IllegalStateException.class);
        fixture.clock.advance(Duration.ofDays(14));
        assertThat(sub.status()).isEqualTo(Status.EXPIRED);
        assertThat(sub.hasAccess()).isFalse();
        assertThatThrownBy(sub::renew).isInstanceOf(IllegalStateException.class);
        assertThatThrownBy(() -> sub.enroll(fixture.monthly, null)).isInstanceOf(IllegalStateException.class);
        assertThat(fixture.gateway.commands).isEmpty();

        var command = sub.enroll(fixture.monthly, fixture.consent(fixture.monthly, false));
        assertThat(command.provider()).isEqualTo(type);
        assertThat(command.installation()).isEqualTo(12);
        assertThat(sub.dispatch(false, fixture.gateway)).isFalse();
        assertThat(sub.reconcile(fixture.result(command, Outcome.CONFIRMED, "pay-1"))).isFalse();
        assertThat(fixture.gateway.commands).isEmpty();
        fixture.deliver(command, Outcome.CONFIRMED, "pay-1");
        assertThat(sub.status()).isEqualTo(Status.ACTIVE);
        fixture.clock.advance(Duration.ofDays(32));
        assertThatThrownBy(sub::renew).isInstanceOf(IllegalStateException.class);
    }

    @ParameterizedTest
    @CsvSource({"BR,EFI,BRL", "MX,CREEM,MXN"})
    void renewsOnlyWhenDueHandlesFailureAndConfirmsAnAnnualPlan(String country, PaymentProviderType type,
            String currency) {
        var fixture = new Fixture(country, type, currency);
        var sub = fixture.sub;
        var annual = new Offer(Plan.PRO, Term.ANNUAL, new BigDecimal("240"), currency);
        var enroll = sub.enroll(annual, fixture.consent(annual, true));
        fixture.deliver(enroll, Outcome.CONFIRMED, "annual");
        assertThat(sub.paidUntil()).isEqualTo(Instant.parse("2025-02-28T12:00:00Z"));
        assertThatThrownBy(sub::renew).isInstanceOf(IllegalStateException.class);

        fixture.clock.now = sub.paidUntil();
        fixture.deliver(sub.renew(), Outcome.REJECTED, null);
        assertThat(sub.status()).isEqualTo(Status.PAYMENT_FAILED);
        assertThat(sub.hasAccess()).isFalse();
        fixture.deliver(sub.renew(), Outcome.CONFIRMED, "renewed");
        assertThat(sub.paidUntil()).isEqualTo(Instant.parse("2026-02-28T12:00:00Z"));
        assertThat(sub.status()).isEqualTo(Status.ACTIVE);
    }

    @ParameterizedTest
    @CsvSource({"BR,EFI,BRL", "CL,CREEM,USD"})
    void changeRequiresFreshConsentAndCancellationTakesEffectAtEndOfPaidTerm(String country,
            PaymentProviderType type, String currency) {
        var fixture = new Fixture(country, type, currency);
        var sub = fixture.sub;
        var originalConsent = fixture.consent(fixture.monthly, true);
        fixture.deliver(sub.enroll(fixture.monthly, originalConsent), Outcome.CONFIRMED, "start");
        var pro = new Offer(Plan.PRO, Term.MONTHLY, new BigDecimal("35"), currency);
        assertThatThrownBy(() -> sub.changePlan(pro, originalConsent)).isInstanceOf(IllegalStateException.class);
        var priorTerm = sub.paidUntil();
        fixture.deliver(sub.changePlan(pro, fixture.consent(pro, true)), Outcome.REJECTED, null);
        assertThat(sub.paidUntil()).isEqualTo(priorTerm);
        assertThat(sub.status()).isEqualTo(Status.ACTIVE);

        fixture.clock.advance(Duration.ofDays(3));
        fixture.deliver(sub.changePlan(pro, fixture.consent(pro, true)), Outcome.CONFIRMED, "pro");
        assertThat(sub.paidUntil()).isAfter(priorTerm);
        fixture.deliver(sub.cancel(), Outcome.CONFIRMED, null);
        assertThat(sub.status()).isEqualTo(Status.NON_RENEWING);
        assertThat(sub.hasAccess()).isTrue();
        fixture.clock.now = sub.paidUntil();
        assertThat(sub.status()).isEqualTo(Status.CANCELLED);
        assertThatThrownBy(sub::renew).isInstanceOf(IllegalStateException.class);
    }

    @ParameterizedTest
    @CsvSource({"BR,EFI,BRL", "MX,CREEM,MXN"})
    void boundsRefundAndIgnoresDuplicateAndForeignReversals(String country, PaymentProviderType type,
            String currency) {
        var fixture = new Fixture(country, type, currency);
        var sub = fixture.sub;
        var initialPayment = "original";
        fixture.deliver(sub.enroll(fixture.monthly, fixture.consent(fixture.monthly, true)),
                Outcome.CONFIRMED, initialPayment);
        var refund = sub.refund(initialPayment, new BigDecimal("8"));
        var result = fixture.deliver(refund, Outcome.CONFIRMED, initialPayment);
        assertThat(sub.reconcile(result)).isFalse();
        assertThat(sub.reconcileReversal(fixture.reversal(initialPayment, "8"))).isFalse();
        assertThat(sub.hasAccess()).isTrue();
        assertThatThrownBy(() -> sub.refund(initialPayment, new BigDecimal("13")))
                .isInstanceOf(IllegalStateException.class);

        assertThat(sub.reconcileReversal(new Reversal(UUID.randomUUID(), 12, type, initialPayment, currency,
                new BigDecimal("20")))).isFalse();
        assertThat(sub.reconcileReversal(fixture.reversal(initialPayment, "20"))).isTrue();
        assertThat(sub.reconcileReversal(fixture.reversal(initialPayment, "8"))).isFalse();
        assertThat(sub.status()).isEqualTo(Status.REVERSED);
        assertThat(sub.hasAccess()).isFalse();
    }

    @ParameterizedTest
    @CsvSource({"BR,EFI,BRL", "CO,CREEM,USD"})
    void holdsStableOperationAcrossTransportFailureAndValidatesProviderConfirmation(String country,
            PaymentProviderType type, String currency) {
        var fixture = new Fixture(country, type, currency);
        var sub = fixture.sub;
        var command = sub.enroll(fixture.monthly, fixture.consent(fixture.monthly, false));
        var otherType = type == PaymentProviderType.EFI ? PaymentProviderType.CREEM : PaymentProviderType.EFI;
        assertThatThrownBy(() -> sub.dispatch(true, new SimulatedGateway(otherType)))
                .isInstanceOf(IllegalStateException.class);
        fixture.gateway.failAfterSubmit = true;
        assertThatThrownBy(() -> sub.dispatch(true, fixture.gateway)).isInstanceOf(IllegalStateException.class);
        fixture.gateway.failAfterSubmit = false;

        assertThatThrownBy(() -> sub.reconcile(new Result(command, Outcome.CONFIRMED, "pay",
                BigDecimal.ONE, currency, fixture.clock.instant()))).isInstanceOf(IllegalStateException.class);
        assertThat(sub.hasAccess()).isFalse();
        fixture.deliver(command, Outcome.CONFIRMED, "pay");
        assertThat(fixture.gateway.commands).containsOnlyKeys(command.operation());
        assertThat(sub.hasAccess()).isTrue();
    }

    @ParameterizedTest
    @CsvSource({"BR,EFI,BRL", "MX,CREEM,MXN"})
    void endsTrialLocallyAndDoesNotRevokeNewCoverageForAReversalOfAnOlderPayment(String country,
            PaymentProviderType type, String currency) {
        var fixture = new Fixture(country, type, currency);
        var sub = fixture.sub;
        sub.startCardlessTrial();
        sub.endCardlessTrial();
        assertThat(sub.status()).isEqualTo(Status.EXPIRED);
        assertThat(fixture.gateway.commands).isEmpty();
        fixture.deliver(sub.enroll(fixture.monthly, fixture.consent(fixture.monthly, true)),
                Outcome.CONFIRMED, "old");
        fixture.clock.now = sub.paidUntil();
        fixture.deliver(sub.renew(), Outcome.CONFIRMED, "new");
        assertThat(sub.reconcileReversal(fixture.reversal("old", "20"))).isTrue();
        assertThat(sub.status()).isEqualTo(Status.ACTIVE);
        assertThat(sub.hasAccess()).isTrue();
    }

    private static final class Fixture {
        private final UUID id = UUID.randomUUID();
        private final TestClock clock = new TestClock();
        private final CashbackSubscription sub;
        private final SimulatedGateway gateway;
        private final Offer monthly;

        private Fixture(String country, PaymentProviderType provider, String currency) {
            sub = new CashbackSubscription(id, 12, country, clock);
            gateway = new SimulatedGateway(provider);
            monthly = new Offer(Plan.START, Term.MONTHLY, new BigDecimal("20"), currency);
        }

        private Consent consent(Offer offer, boolean recurring) {
            return new Consent(id, "merchant", offer, "test-terms", clock.instant(), recurring);
        }

        private Result deliver(Command command, Outcome outcome, String payment) {
            assertThat(sub.dispatch(true, gateway)).isTrue();
            assertThat(gateway.commands.get(command.operation())).isEqualTo(command);
            Result result = result(command, outcome, payment);
            assertThat(sub.reconcile(result)).isTrue();
            return result;
        }

        private Result result(Command command, Outcome outcome, String payment) {
            BigDecimal amount = command.action() == Action.REFUND ? command.refundAmount() : command.offer().amount();
            return new Result(command, outcome, payment, amount, command.offer().currency(), clock.instant());
        }

        private Reversal reversal(String payment, String cumulative) {
            return new Reversal(id, 12, gateway.provider(), payment, monthly.currency(), new BigDecimal(cumulative));
        }
    }

    private static final class SimulatedGateway implements Gateway {
        private final PaymentProviderType provider;
        private final Map<UUID, Command> commands = new HashMap<>();
        private boolean failAfterSubmit;

        private SimulatedGateway(PaymentProviderType provider) {
            this.provider = provider;
        }

        @Override
        public PaymentProviderType provider() {
            return provider;
        }

        @Override
        public void submit(Command command) {
            Command previous = commands.putIfAbsent(command.operation(), command);
            assertThat(previous == null || previous.equals(command)).isTrue();
            if (failAfterSubmit) {
                throw new IllegalStateException("simulated transport error");
            }
        }
    }

    private static final class TestClock extends Clock {
        private Instant now = Instant.parse("2024-02-29T12:00:00Z");

        @Override
        public ZoneId getZone() {
            return ZoneOffset.UTC;
        }

        @Override
        public Clock withZone(ZoneId zone) {
            return Clock.fixed(now, zone);
        }

        @Override
        public Instant instant() {
            return now;
        }

        private void advance(Duration duration) {
            now = now.plus(duration);
        }
    }
}
