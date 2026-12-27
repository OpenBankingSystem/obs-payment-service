package ua.obs.payment.transport;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.google.protobuf.Timestamp;
import java.time.Instant;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import ua.obs.payment.api.v1.BackofficeListPaymentsRequest;
import ua.obs.payment.api.v1.PaymentState;
import ua.obs.payment.api.v1.PaymentType;
import ua.obs.payment.domain.PaymentProblem;

class BackofficePaymentWireMapperTest {
    @Test void employeeContractRequiresCanonicalVariantTwoIdentifiers() {
        UUID id = UUID.randomUUID();
        assertThat(BackofficePaymentWireMapper.identifier(id.toString())).isEqualTo(id);
        for (String value : new String[] {id.toString().toUpperCase(), "1-1-1-1-1", "00000000-0000-0000-0000-000000000000"}) {
            assertThatThrownBy(() -> BackofficePaymentWireMapper.identifier(value))
                    .isInstanceOf(PaymentProblem.class).hasMessage("INVALID_REQUEST");
        }
    }

    @Test void filterPreservesOptionalFieldsAndTimestampPrecision() {
        assertThat(BackofficePaymentWireMapper.filter(BackofficeListPaymentsRequest.getDefaultInstance()).clientId()).isNull();
        UUID clientId = UUID.randomUUID();
        var request = BackofficeListPaymentsRequest.newBuilder().setClientId(clientId.toString())
                .setState(PaymentState.PAYMENT_STATE_READY).setType(PaymentType.PAYMENT_TYPE_SWIFT).setCurrency("USD")
                .setCreatedFrom(Timestamp.newBuilder().setSeconds(42).setNanos(123)).build();
        var filter = BackofficePaymentWireMapper.filter(request);
        assertThat(filter.clientId()).isEqualTo(clientId);
        assertThat(filter.state()).isEqualTo(ua.obs.payment.domain.PaymentState.READY);
        assertThat(filter.type()).isEqualTo(ua.obs.payment.domain.PaymentType.SWIFT);
        assertThat(filter.currency()).isEqualTo("USD");
        assertThat(filter.from()).isEqualTo(Instant.ofEpochSecond(42, 123));
        assertThat(filter.to()).isNull();
    }

    @Test void invalidProtobufTimestampsRemainClientErrors() {
        var request = BackofficeListPaymentsRequest.newBuilder()
                .setCreatedFrom(Timestamp.newBuilder().setSeconds(253402300800L)).build();
        assertThatThrownBy(() -> BackofficePaymentWireMapper.filter(request))
                .isInstanceOf(PaymentProblem.class).hasMessage("INVALID_REQUEST");
    }
}
