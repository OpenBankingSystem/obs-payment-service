package ua.obs.payment.integration.reference;

import java.time.Clock;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

@Configuration(proxyBeanMethods = false)
class ReferenceConfiguration {
    @Bean PaymentReferenceData paymentReferenceData(ReferenceProperties properties, Clock clock) {
        return properties.configured() ? new GrpcPaymentReferenceData(properties, clock) : new StubPaymentReferenceData();
    }
}
