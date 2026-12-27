package ua.obs.payment.integration.compliance;

import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

@Configuration(proxyBeanMethods = false)
class ComplianceConfiguration {
    @Bean PaymentScreening paymentScreening(ComplianceProperties properties) {
        return new GrpcPaymentScreening(properties);
    }
}
