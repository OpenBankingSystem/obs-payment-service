package ua.obs.payment.audit;

import javax.sql.DataSource;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.boot.kafka.autoconfigure.KafkaProperties;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.kafka.core.DefaultKafkaProducerFactory;
import org.springframework.kafka.core.KafkaTemplate;
import org.springframework.scheduling.annotation.EnableScheduling;
import org.springframework.transaction.PlatformTransactionManager;
import ua.obs.messaging.AuditOutboxRelay;
import ua.obs.messaging.AuditOutboxStore;
import ua.obs.payment.integration.kafka.ReliableProducers;

@Configuration(proxyBeanMethods=false)
@EnableScheduling
@EnableConfigurationProperties(KafkaProperties.class)
public class AuditConfiguration {
    @Bean
    AuditOutboxStore auditOutboxStore(DataSource dataSource, PlatformTransactionManager manager,
            @Value("${obs.audit.schema:payment}") String schema) {
        return new AuditOutboxStore(dataSource, manager, schema);
    }
    @Bean
    org.springframework.boot.web.servlet.FilterRegistrationBean<AuditHttpFailureFilter> auditHttpFailureFilter(AuditTrail audit) {
        var registration=new org.springframework.boot.web.servlet.FilterRegistrationBean<>(new AuditHttpFailureFilter(audit));
        registration.setOrder(org.springframework.core.Ordered.HIGHEST_PRECEDENCE+10);
        return registration;
    }
    @Bean("auditKafkaProducerFactory")
    @ConditionalOnProperty(prefix="obs.audit", name="relay-enabled", havingValue="true", matchIfMissing=true)
    DefaultKafkaProducerFactory<String, String> auditKafkaProducerFactory(KafkaProperties properties,
            @Value("${obs.audit.publish-timeout-ms:10000}") long timeoutMillis) {
        return ReliableProducers.factory(properties, timeoutMillis);
    }
    @Bean("auditKafkaTemplate")
    @ConditionalOnProperty(prefix="obs.audit", name="relay-enabled", havingValue="true", matchIfMissing=true)
    KafkaTemplate<String, String> auditKafkaTemplate(@Qualifier("auditKafkaProducerFactory") DefaultKafkaProducerFactory<String, String> factory) {
        return new KafkaTemplate<>(factory);
    }
    @Bean
    @ConditionalOnProperty(prefix="obs.audit", name="relay-enabled", havingValue="true", matchIfMissing=true)
    AuditOutboxRelay auditOutboxRelay(AuditOutboxStore store, @Qualifier("auditKafkaTemplate") KafkaTemplate<String, String> kafka,
            @Value("${obs.audit.batch-size:100}") int batchSize, @Value("${obs.audit.publish-timeout-ms:10000}") long timeoutMillis) {
        return new AuditOutboxRelay(store, kafka, batchSize, timeoutMillis);
    }
}
