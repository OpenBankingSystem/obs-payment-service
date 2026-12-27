package ua.obs.payment.application;

import static org.assertj.core.api.Assertions.*;
import static org.mockito.Mockito.*;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import ua.obs.payment.domain.*;
import ua.obs.payment.integration.*;
import ua.obs.payment.web.UahPaymentRequest;

class UahPaymentPreparationTest {
    private final PaymentAccess access = mock(PaymentAccess.class);
    private final PaymentActor actor = new PaymentActor(UUID.randomUUID(), UUID.randomUUID(), UUID.randomUUID(), "token", "test");
    private final UUID source = UUID.randomUUID(), destination = UUID.randomUUID();
    private final LocalDate date = LocalDate.of(2026, 10, 11);
    private final Party recipient = new Party("ua71 3223 1300 0002 6000 9990 1009 0", "ТОВ Одержувач", "12345678", null, "Банк", "UA", null, "U", null, null);

    @Test void createsCompleteFormWithExactKopecksNormalizedIbanAndIncludedVat() {
        var prepared = UahPaymentPreparation.prepare(access, actor, form(PaymentCategory.COUNTERPARTY, new BigDecimal("1000.00"), true, 20, List.of(), recipient).data());
        assertThat(prepared.amountMinor()).isEqualTo(100000);
        assertThat(prepared.valueDate()).isEqualTo(date);
        assertThat(prepared.beneficiary().account()).isEqualTo("UA713223130000026000999010090");
        assertThat(prepared.beneficiary().bankCode()).isEqualTo("322313");
        assertThat(prepared.domestic().vatAmountMinor()).isEqualTo(16667);
        assertThat(PaymentRules.validate(prepared, true)).isEmpty();
        verifyNoInteractions(access);
    }

    @Test void acceptsBudgetDetailsWithoutTaxCodeForNonTaxBudgetPayments() {
        var prepared = UahPaymentPreparation.prepare(access, actor, form(PaymentCategory.BUDGET, BigDecimal.ONE, false, null,
                List.of(new TaxInfo(null, "Поповнення електронного рахунку")), recipient).data());
        assertThat(prepared.domestic().vatAmountMinor()).isZero();
        assertThat(PaymentRules.validate(prepared, true)).isEmpty();
        var missing = UahPaymentPreparation.prepare(access, actor, form(PaymentCategory.BUDGET, BigDecimal.ONE, false, null, List.of(), recipient).data());
        assertThat(PaymentRules.validate(missing, true)).contains(new ValidationIssue("taxes", "BUDGET_DETAILS_REQUIRED"));
    }

    @Test void resolvesOwnAccountAndRejectsDifferentRecipientIban() {
        when(access.readAccount(actor, destination)).thenReturn(new PaymentAccount(destination,
                "UA713223130000026000999010090", "ТОВ Власник", "UAH", 1000L));
        var prepared = UahPaymentPreparation.prepare(access, actor, form(PaymentCategory.OWN_ACCOUNTS, BigDecimal.TEN, false, null, List.of(), null).data());
        assertThat(prepared.type()).isEqualTo(PaymentType.INTERNAL);
        assertThat(prepared.beneficiary().name()).isEqualTo("ТОВ Власник");
        assertThat(PaymentRules.validate(prepared, true)).isEmpty();
        var different = new Party("UA903052992990004149123456789", "Different", null, null, null, null, null);
        assertThatThrownBy(() -> UahPaymentPreparation.prepare(access, actor, form(PaymentCategory.OWN_ACCOUNTS, BigDecimal.TEN, false, null, List.of(), different).data()))
                .isInstanceOf(PaymentValidationProblem.class);
    }

    @Test void rejectsFractionalKopecksAndOverflowInsteadOfRoundingPayments() {
        assertThatThrownBy(() -> form(PaymentCategory.COUNTERPARTY, new BigDecimal("0.001"), false, null, List.of(), recipient).data())
                .isInstanceOf(PaymentValidationProblem.class);
        assertThatThrownBy(() -> form(PaymentCategory.COUNTERPARTY, new BigDecimal("92233720368547758.08"), false, null, List.of(), recipient).data())
                .isInstanceOf(PaymentValidationProblem.class);
        assertThat(IncludedVat.amount(Long.MAX_VALUE, 20)).isEqualTo(1537228672809129301L);
        assertThat(IncludedVat.amount(3, 100)).isEqualTo(2L);
    }

    @Test void malformedAuthoritativeDestinationIsAnUnavailableDependency() {
        when(access.readAccount(actor, destination)).thenReturn(new PaymentAccount(destination, "invalid", "ТОВ Власник", "UAH", null));
        assertThatThrownBy(() -> UahPaymentPreparation.prepare(access, actor,
                form(PaymentCategory.OWN_ACCOUNTS, BigDecimal.TEN, false, null, List.of(), null).data()))
                .isInstanceOfSatisfying(PaymentProblem.class, failure -> {
                    assertThat(failure.httpStatus()).isEqualTo(503);
                    assertThat(failure.code()).isEqualTo("INVALID_ACCOUNT_RESPONSE");
                });
    }

    @Test void rejectsInconsistentVatAndCurrencyMetadata() {
        var excluded = form(PaymentCategory.COUNTERPARTY, BigDecimal.TEN, false, 20, List.of(), recipient).data();
        assertThatThrownBy(() -> UahPaymentPreparation.prepare(access, actor, excluded)).isInstanceOf(PaymentValidationProblem.class);
        var wrongCurrency = new UahPaymentRequest(PaymentCategory.COUNTERPARTY, source, null, date, "P-1", null,
                TransferPriority.STANDARD, "UAH", "840", BigDecimal.TEN, recipient, "Оплата", false, null, List.of());
        assertThatThrownBy(() -> UahPaymentPreparation.prepare(access, actor, wrongCurrency.data())).isInstanceOf(PaymentValidationProblem.class);
        var missingRate = UahPaymentPreparation.prepare(access, actor, form(PaymentCategory.COUNTERPARTY, BigDecimal.TEN, true, null, List.of(), recipient).data());
        assertThat(PaymentRules.validate(missingRate, true)).contains(new ValidationIssue("domestic.vatRatePercent", "REQUIRED"));
    }

    private UahPaymentRequest form(PaymentCategory category, BigDecimal amount, boolean vat, Integer rate, List<TaxInfo> taxes, Party beneficiary) {
        return new UahPaymentRequest(category, source, category == PaymentCategory.OWN_ACCOUNTS ? destination : null,
                date, "P-1", null, TransferPriority.STANDARD, "UAH", "980", amount, beneficiary, "Оплата послуг", vat, rate, taxes);
    }
}
