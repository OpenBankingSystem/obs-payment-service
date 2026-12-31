package ua.obs.payment.application;

import org.junit.jupiter.api.Test;
import org.springframework.test.util.ReflectionTestUtils;
import tools.jackson.databind.json.JsonMapper;
import ua.obs.payment.domain.*;
import ua.obs.payment.integration.*;
import ua.obs.payment.persistence.*;
import java.time.*;
import java.util.*;
import static org.assertj.core.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

class PaymentRecoveryTest {
    private static final UUID ID = UUID.fromString("01991df1-1000-7000-8000-000000000001");
    private static final UUID CLIENT = UUID.fromString("01991df1-1000-7000-8000-000000000002");
    private static final UUID USER = UUID.fromString("01991df1-1000-7000-8000-000000000003");
    private static final Instant NOW = Instant.parse("2026-10-08T12:00:00Z");
    private final PaymentRepository payments = mock(PaymentRepository.class);
    private final DispatchOutboxRepository outbox = mock(DispatchOutboxRepository.class);
    private final PaymentHistoryRepository history = mock(PaymentHistoryRepository.class);
    private final PaymentAccess access = mock(PaymentAccess.class);
    private final PaymentCodec codec = new PaymentCodec(JsonMapper.builder().build());
    private final ua.obs.payment.integration.compliance.PaymentScreening screening = mock(ua.obs.payment.integration.compliance.PaymentScreening.class);
    private final PaymentActor actor = new PaymentActor(USER, USER, CLIENT, "secret", "rest");

    @Test void exhaustedAttemptsLeaveTheOutcomeUnknownAndAllowARepeatedLookupOfTheSamePayment() {
        var payment = payment(); var dispatch = new DispatchOutboxEntity(ID, NOW, NOW, UUID.randomUUID());
        when(payments.lockForDispatch(ID)).thenReturn(Optional.of(payment));
        when(outbox.claimDue(any())).thenReturn(Optional.of(dispatch));
        when(outbox.lockByPaymentId(ID)).thenReturn(Optional.of(dispatch));
        var sender = sender();
        var first = sender.claim().orElseThrow();
        assertThat(sender.complete(first, BankResult.retry("BANK_UNAVAILABLE"))).isTrue();
        assertThat(payment.getState()).isEqualTo(PaymentState.QUEUED);
        var second = sender.claim().orElseThrow();
        assertThat(second.reconciliationRequired()).isTrue();
        assertThat(sender.complete(second, BankResult.retry("BANK_UNAVAILABLE"))).isTrue();
        assertThat(payment.getState()).isEqualTo(PaymentState.OUTCOME_UNKNOWN);
        assertThat(payment.getFailureCode()).isNull();
        assertThat(dispatch.getState()).isEqualTo("PENDING");
        var hash = payment.getContentHash();
        when(payments.existsByIdAndClientId(ID, CLIENT)).thenReturn(true);
        when(payments.lock(ID, CLIENT)).thenReturn(Optional.of(payment));
        when(access.checkAccounts(eq(actor), any())).thenReturn(new AccountCheck(true, "OK", 4, 5));
        var result = operations().retry(actor, "recover", ID, payment.getRevision());
        assertThat(result.id()).isEqualTo(ID);
        assertThat(result.state()).isEqualTo(PaymentState.QUEUED);
        assertThat(result.contentHash()).isEqualTo(hash);
        assertThat(result.authorizationReference()).isEqualTo("verified-signature");
        assertThat(dispatch.getAttempts()).isZero();
        assertThat(dispatch.getState()).isEqualTo("PENDING");
        assertThat(dispatch.isRetryAllowed()).isFalse();
        assertThat(dispatch.isReconciliationRequired()).isTrue();
        verify(outbox, never()).save(any());
        verify(screening).requireClear(eq(CLIENT), eq(ID), any());
        verify(access).require(actor, "PAYMENTS_SEND", "SEND", ID.toString());
    }
    @Test void permanentProviderFailureCannotBecomeRetryableBySupplyingExhaustionCode() {
        var payment = payment(); var dispatch = new DispatchOutboxEntity(ID, NOW, NOW, UUID.randomUUID());
        when(payments.lockForDispatch(ID)).thenReturn(Optional.of(payment));
        when(outbox.claimDue(any())).thenReturn(Optional.of(dispatch));
        when(outbox.lockByPaymentId(ID)).thenReturn(Optional.of(dispatch));
        var sender = sender(); var claim = sender.claim().orElseThrow();
        sender.complete(claim, new BankResult(false, null, "DISPATCH_ATTEMPTS_EXHAUSTED", false));
        assertThat(dispatch.isRetryAllowed()).isFalse();
        when(payments.existsByIdAndClientId(ID, CLIENT)).thenReturn(true);
        when(payments.lock(ID, CLIENT)).thenReturn(Optional.of(payment));
        assertThatThrownBy(() -> operations().retry(actor, "permanent", ID, payment.getRevision()))
                .isInstanceOfSatisfying(PaymentProblem.class, e -> assertThat(e.code()).isEqualTo("PAYMENT_NOT_RETRYABLE"));
        verify(access, never()).checkAccounts(any(), any());
    }
    @Test void expiredOrSupersededLeaseCannotPersistAcceptedProviderResult() {
        var payment = payment(); var dispatch = new DispatchOutboxEntity(ID, NOW, NOW, UUID.randomUUID());
        var old = UUID.randomUUID(); dispatch.claim(old, NOW.minusSeconds(1), NOW.minusSeconds(3));
        when(outbox.lockByPaymentId(ID)).thenReturn(Optional.of(dispatch));
        var claim = new DispatchClaim(codec.snapshot(payment), old, dispatch.getAssessmentId(), false);
        assertThat(sender().complete(claim, new BankResult(true, "BANK-ACCEPTED", null, false))).isFalse();
        dispatch.claim(UUID.randomUUID(), NOW.plusSeconds(3), NOW);
        assertThat(sender().complete(claim, new BankResult(true, "BANK-ACCEPTED", null, false))).isFalse();
        verify(payments, never()).lockForDispatch(any());
    }
    @Test void crossTenantRetryUsesScopedLookupBeforeOutboxLock() {
        when(payments.existsByIdAndClientId(ID, CLIENT)).thenReturn(false);
        assertThatThrownBy(() -> operations().retry(actor, "tenant", ID, 1)).isInstanceOfSatisfying(PaymentProblem.class,
                e -> assertThat(e.code()).isEqualTo("PAYMENT_NOT_FOUND"));
        verify(outbox, never()).lockByPaymentId(any());
    }
    private PaymentOperations operations() {
        var clock = Clock.fixed(NOW, ZoneOffset.UTC);
        var locks = mock(RequestLocks.class);
        var requests = new PaymentRequests(mock(IdempotencyRepository.class), codec, locks, clock);
        return new PaymentOperations(payments, history, requests, mock(BankEventRepository.class), outbox,
                access, codec, locks, clock,
                new PaymentTestSigningPolicy(false, new org.springframework.mock.env.MockEnvironment()),
                new PaymentValidation(access, new PaymentReferenceChecks(
                new ua.obs.payment.integration.reference.StubPaymentReferenceData(), java.time.Clock.systemUTC(), new java.math.BigDecimal("400000"))), screening, mock(ua.obs.payment.integration.antifraud.PaymentRisk.class), mock(PaymentRiskReviews.class), mock(BeneficiaryDirectory.class), mock(ua.obs.payment.audit.ServiceAudit.class));
    }
    private PaymentDispatchStore sender() {
        return new PaymentDispatchStore(outbox, payments, history, codec, Clock.fixed(NOW, ZoneOffset.UTC),
                Duration.ofSeconds(10), Duration.ZERO, 2, Duration.ofMinutes(15), mock(ua.obs.payment.audit.ServiceAudit.class));
    }
    private PaymentEntity payment() {
        var data = new PaymentData(PaymentType.DOMESTIC, USER, null, "PAYMENT", LocalDate.of(2026,10,8), LocalDate.of(2026,10,8), 100L, "UAH", "Services",
                new Party("UA713223130000026000999010090", "Beneficiary", "12345678", "322313", "Bank", "UA", null, "U", null, null), List.of(), null, null, null);
        var payment = new PaymentEntity(CLIENT, USER, codec.json(data), codec.hash(data), NOW);
        ReflectionTestUtils.setField(payment, "id", ID);
        payment.authorize("verified-signature", NOW); payment.transition(PaymentState.QUEUED, NOW);
        return payment;
    }
}
