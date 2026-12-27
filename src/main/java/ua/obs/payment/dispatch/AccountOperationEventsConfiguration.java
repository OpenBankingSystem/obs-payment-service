package ua.obs.payment.dispatch;

import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.boot.kafka.autoconfigure.KafkaProperties;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.kafka.core.DefaultKafkaProducerFactory;
import org.springframework.kafka.core.KafkaTemplate;
import ua.obs.payment.application.AccountOperationEvents;
import ua.obs.payment.integration.kafka.ReliableProducers;

@Configuration(proxyBeanMethods = false)
@ConditionalOnProperty(name = "payment.operation-events.relay-enabled", havingValue = "true", matchIfMissing = true)
@EnableConfigurationProperties(KafkaProperties.class)
public class AccountOperationEventsConfiguration {
    @Bean
    DefaultKafkaProducerFactory<String, String> operationEventsProducerFactory(KafkaProperties properties,
            @Value("${payment.operation-events.publish-timeout-ms:10000}") long timeoutMillis) {
        return ReliableProducers.factory(properties, timeoutMillis);
    }
    @Bean
    KafkaTemplate<String, String> operationEventsKafkaTemplate(
            @Qualifier("operationEventsProducerFactory") DefaultKafkaProducerFactory<String, String> factory) {
        return new KafkaTemplate<>(factory);
    }
    @Bean
    AccountOperationPublisher accountOperationPublisher(AccountOperationEvents events,
            @Qualifier("operationEventsKafkaTemplate") KafkaTemplate<String, String> kafka,
            @Value("${payment.operation-events.topic:obs.payment.account-operations.v1}") String topic,
            @Value("${payment.operation-events.batch-size:100}") int batchSize,
            @Value("${payment.operation-events.publish-timeout-ms:10000}") long timeoutMillis) {
        return new AccountOperationPublisher(events, kafka, topic, batchSize, timeoutMillis);
    }
}
