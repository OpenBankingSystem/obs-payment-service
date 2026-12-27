package ua.obs.payment.application;

import java.lang.reflect.Modifier;
import java.time.Instant;
import java.time.LocalDate;
import java.util.Arrays;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.springframework.test.util.ReflectionTestUtils;
import org.springframework.transaction.annotation.AnnotationTransactionAttributeSource;
import tools.jackson.databind.json.JsonMapper;
import ua.obs.payment.domain.*;
import ua.obs.payment.integration.AccountCheck;
import ua.obs.payment.integration.PaymentAccess;
import ua.obs.payment.persistence.PaymentEntity;
import ua.obs.payment.persistence.PaymentHistoryRepository;
import ua.obs.payment.persistence.PaymentRepository;

import static org.assertj.core.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

class PaymentReadsTest {
    private static final UUID ID = UUID.fromString("01991df1-1000-7000-8000-000000000001");
    private static final UUID CLIENT = UUID.fromString("01991df1-1000-7000-8000-000000000002");
    private static final UUID USER = UUID.fromString("01991df1-1000-7000-8000-000000000003");
    private static final UUID SOURCE = UUID.fromString("01991df1-1000-7000-8000-000000000004");
    private final PaymentRepository payments = mock(PaymentRepository.class);
    private final PaymentHistoryRepository history = mock(PaymentHistoryRepository.class);
    private final PaymentAccess access = mock(PaymentAccess.class);
    private final PaymentCodec codec = new PaymentCodec(JsonMapper.builder().build());
    private final PaymentReads reads = new PaymentReads(payments, history, access, codec, new PaymentValidation(access, new PaymentReferenceChecks(
                new ua.obs.payment.integration.reference.StubPaymentReferenceData(), java.time.Clock.systemUTC(), new java.math.BigDecimal("400000"))));
    private final PaymentActor actor = new PaymentActor(USER, USER, CLIENT, "secret", "rest");

    @AfterEach
    void readsNeverRequestExclusivePaymentLocks() {
        verify(payments, never()).lock(any(), any());
        verify(payments, never()).lockForDispatch(any());
    }

    @Test
    void readsPaymentThroughCurrentTenantAndReadPermission() {
        var payment = payment();
        when(payments.findByIdAndClientId(ID, CLIENT)).thenReturn(Optional.of(payment));

        assertThat(reads.get(actor, ID)).isEqualTo(codec.snapshot(payment));

        verify(access).require(actor, "PAYMENTS_READ", "READ", ID.toString());
        verify(payments, never()).findById(any());
    }

    @Test
    void validatesObservedRevisionWithoutChangingThePayment() {
        var payment = payment();
        when(payments.findByIdAndClientId(ID, CLIENT)).thenReturn(Optional.of(payment));
        when(access.checkAccounts(actor, data())).thenReturn(new AccountCheck(true, "OK", 7, 9));
        var before = codec.snapshot(payment);

        var result = reads.validate(actor, ID, payment.getRevision());

        assertThat(result.valid()).isTrue();
        assertThat(result.issues()).isEmpty();
        assertThat(result.accountRevision()).isEqualTo(7);
        assertThat(result.policyRevision()).isEqualTo(9);
        // A transfer between own accounts carries no codes to verify.
        assertThat(result.warnings()).isEmpty();
        assertThat(result.regulatoryAssessment()).isEqualTo(new RegulatoryAssessment("1", false, false, true));
        assertThat(codec.snapshot(payment)).isEqualTo(before);
        verify(access).require(actor, "PAYMENTS_CREATE", "CREATE", ID.toString());
        verify(payments, never()).flush();
        verify(payments, never()).save(any());
    }

    @Test
    void staleValidationRejectsBeforeCheckingAccounts() {
        when(payments.findByIdAndClientId(ID, CLIENT)).thenReturn(Optional.of(payment()));

        assertProblem("REVISION_CONFLICT", () -> reads.validate(actor, ID, 2));

        verify(access, never()).checkAccounts(any(), any());
    }

    @Test
    void historyAndValidationCannotReadAnotherTenantsPayment() {
        when(payments.findByIdAndClientId(ID, CLIENT)).thenReturn(Optional.empty());

        assertProblem("PAYMENT_NOT_FOUND", () -> reads.history(actor, ID, 0, 50));
        assertProblem("PAYMENT_NOT_FOUND", () -> reads.validate(actor, ID, 1));

        verifyNoInteractions(history);
        verify(access, never()).checkAccounts(any(), any());
        verify(payments, never()).findById(any());
    }

    @Test
    void invalidValidationIdentifiersDoNotReachPersistence() {
        assertProblem("INVALID_PAYMENT_ID", () -> reads.validate(actor, null, 1));
        assertProblem("INVALID_REVISION", () -> reads.validate(actor, ID, 0));
        assertProblem("INVALID_REVISION", () -> reads.validate(actor, ID, -1));

        verifyNoInteractions(payments, history);
    }

    @Test
    void deniedReadStopsBeforePersistence() {
        doThrow(new PaymentProblem(403, "ACCESS_DENIED"))
                .when(access).require(actor, "PAYMENTS_READ", "READ", ID.toString());

        assertProblem("ACCESS_DENIED", () -> reads.get(actor, ID));

        verifyNoInteractions(payments, history);
    }

    @Test
    void unauthenticatedReadsStopBeforeAccessChecksAndPersistence() {
        assertProblem("UNAUTHENTICATED", () -> reads.get(null, ID));

        verifyNoInteractions(access, payments, history);
    }

    @Test
    void everyReadOperationUsesReadOnlyTransactionMetadata() {
        var source = new AnnotationTransactionAttributeSource();
        var methods = Arrays.stream(PaymentReads.class.getDeclaredMethods())
                .filter(method -> Modifier.isPublic(method.getModifiers()) && !method.isSynthetic()).toList();
        assertThat(methods).isNotEmpty();
        for (var method : methods) {
            var attribute = source.getTransactionAttribute(method, PaymentReads.class);
            assertThat(attribute).as("transaction for %s", method.getName()).isNotNull();
            assertThat(attribute.isReadOnly()).as("read-only transaction for %s", method.getName()).isTrue();
        }
    }

    private PaymentEntity payment() {
        var data = data();
        var payment = new PaymentEntity(CLIENT, USER, codec.json(data), codec.hash(data), Instant.parse("2026-10-08T12:00:00Z"));
        ReflectionTestUtils.setField(payment, "id", ID);
        return payment;
    }

    private PaymentData data() {
        var date = LocalDate.of(2026, 10, 8);
        return new PaymentData(PaymentType.INTERNAL, SOURCE, ID, "READ-1", date, date, 100L,
                "UAH", "Transfer", null, List.of(), null, null, null);
    }

    private static void assertProblem(String code, org.assertj.core.api.ThrowableAssert.ThrowingCallable operation) {
        assertThatThrownBy(operation).isInstanceOfSatisfying(PaymentProblem.class,
                problem -> assertThat(problem.code()).isEqualTo(code));
    }
}
