package ua.obs.payment;

import com.google.protobuf.util.JsonFormat;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDate;
import java.util.*;
import java.util.concurrent.CompletableFuture;
import org.apache.kafka.clients.admin.*;
import org.apache.kafka.clients.consumer.*;
import org.apache.kafka.common.TopicPartition;
import org.apache.kafka.common.serialization.StringDeserializer;
import org.flywaydb.core.Flyway;
import org.junit.jupiter.api.*;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.kafka.core.KafkaTemplate;
import org.springframework.test.annotation.DirtiesContext;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.transaction.IllegalTransactionStateException;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;
import org.testcontainers.kafka.KafkaContainer;
import org.testcontainers.postgresql.PostgreSQLContainer;
import ua.obs.payment.api.v1.AccountOperationEvent;
import ua.obs.payment.api.v1.PostedDirection;
import ua.obs.payment.application.AccountOperationEvents;
import ua.obs.payment.application.BankAccountOperations;
import ua.obs.payment.dispatch.AccountOperationPublisher;
import ua.obs.payment.domain.AccountOperationCommand;
import ua.obs.payment.domain.OperationDirection;
import ua.obs.payment.integration.BankGateway;
import ua.obs.payment.integration.PaymentAccess;
import ua.obs.payment.testsupport.TlsTestMaterial;

import static org.assertj.core.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

/** Real PostgreSQL outbox and real Kafka; the scheduler is idle so that each test drives the relay itself. */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT, properties = {
        "spring.grpc.server.port=0", "payment.dispatch.enabled=false", "management.tracing.enabled=false",
        "management.otlp.metrics.export.enabled=false", "obs.audit.relay-enabled=false",
        "payment.operation-events.relay-enabled=true", "payment.operation-events.poll-interval-ms=3600000",
        "payment.operation-events.batch-size=2"})
@DirtiesContext(classMode = DirtiesContext.ClassMode.AFTER_CLASS)
class AccountOperationEventsIntegrationTest {
    private static final String TOPIC = "obs.payment.account-operations.v1";
    private static final String BANK = "spiffe://obs.test/bank";
    private static final UUID CLIENT = UUID.randomUUID();
    private static final PostgreSQLContainer DATABASE = new PostgreSQLContainer("postgres:18-alpine");
    private static final KafkaContainer KAFKA = new KafkaContainer("apache/kafka-native:3.8.0");
    private static TlsTestMaterial pki;
    private static TlsTestMaterial.Leaf server;
    static {
        try {
            org.testcontainers.lifecycle.Startables.deepStart(DATABASE, KAFKA).join();
            pki = new TlsTestMaterial();
            server = pki.leaf("server");
            try (var admin = Admin.create(Map.<String, Object>of("bootstrap.servers", KAFKA.getBootstrapServers()))) {
                admin.createTopics(List.of(new NewTopic(TOPIC, 3, (short) 1))).all().get();
            }
        } catch (Exception failure) { throw new ExceptionInInitializerError(failure); }
    }

    @DynamicPropertySource static void properties(DynamicPropertyRegistry values) {
        values.add("spring.datasource.url", DATABASE::getJdbcUrl);
        values.add("spring.datasource.username", DATABASE::getUsername);
        values.add("spring.datasource.password", DATABASE::getPassword);
        values.add("spring.kafka.bootstrap-servers", KAFKA::getBootstrapServers);
        values.add("spring.ssl.bundle.pem.payment-server.keystore.certificate", () -> server.certificate().toString());
        values.add("spring.ssl.bundle.pem.payment-server.keystore.private-key", () -> server.key().toString());
        values.add("spring.ssl.bundle.pem.payment-server.truststore.certificate", () -> pki.authority.toString());
    }

    @Autowired BankAccountOperations bank;
    @Autowired AccountOperationEvents events;
    @Autowired AccountOperationPublisher publisher;
    @Autowired PlatformTransactionManager transactions;
    @Autowired JdbcTemplate sql;
    @MockitoBean PaymentAccess access;
    @MockitoBean BankGateway gateway;
    private final UUID account = UUID.randomUUID();

    @BeforeEach void prepare() { sql.execute("TRUNCATE payment.account_operations CASCADE"); }
    @AfterAll static void close() throws Exception { KAFKA.stop(); DATABASE.stop(); pki.close(); }

    @Test void everyNewMovementIsPublishedOnceWithItsWholeContract() throws Exception {
        var command = command("bank-1", LocalDate.of(2026, 10, 12), "12345678", "D-1");
        var stored = bank.record(command, BANK);
        assertThat(bank.record(command, BANK)).isEqualTo(stored);
        // More rows than one batch are drained in a single tick.
        for (int i = 2; i <= 5; i++) bank.record(command("bank-" + i, null, null, null), BANK);
        publisher.publish();
        publisher.publish();

        var records = consume();
        assertThat(records).hasSize(5).allSatisfy(record -> assertThat(record.key()).isEqualTo(account.toString()));
        var event = records.stream().map(AccountOperationEventsIntegrationTest::parse)
                .filter(value -> value.getBankOperationId().equals("bank-1")).findFirst().orElseThrow();
        assertThat(UUID.fromString(event.getEventId()).version()).isEqualTo(7);
        assertThat(event.getSchemaVersion()).isEqualTo(1);
        assertThat(event.getOperationId()).isEqualTo(stored.id().toString());
        assertThat(event.getClientId()).isEqualTo(CLIENT.toString());
        assertThat(event.getAccountId()).isEqualTo(account.toString());
        assertThat(event.getDirection()).isEqualTo(PostedDirection.POSTED_DIRECTION_INCOMING);
        assertThat(event.getAmountMinor()).isEqualTo(12345);
        assertThat(event.getCurrency()).isEqualTo("UAH");
        assertThat(Instant.ofEpochSecond(event.getOccurredAt().getSeconds(), event.getOccurredAt().getNanos())).isEqualTo(stored.occurredAt());
        assertThat(Instant.ofEpochSecond(event.getRecordedAt().getSeconds(), event.getRecordedAt().getNanos())).isEqualTo(stored.recordedAt());
        assertThat(event.getBookingDate()).isEqualTo("2026-10-12");
        assertThat(event.hasValueDate()).isFalse();
        assertThat(event.getCounterpartyTaxId()).isEqualTo("12345678");
        assertThat(event.getDocumentNumber()).isEqualTo("D-1");
        assertThat(event.hasPaymentId()).isFalse();
        assertThat(states()).containsOnly("PUBLISHED").hasSize(5);
    }

    @Test void eventCommitsOnlyTogetherWithTheMovement() {
        new TransactionTemplate(transactions).executeWithoutResult(status -> {
            bank.record(command("rolled-back", null, null, null), BANK);
            status.setRollbackOnly();
        });
        assertThat(states()).isEmpty();
        var stored = bank.record(command("alone", null, null, null), BANK);
        assertThatThrownBy(() -> events.recorded(stored)).isInstanceOf(IllegalTransactionStateException.class);
    }

    @Test void unacknowledgedEventsKeepTheirIdentityAndAreRetried() {
        bank.record(command("retry", null, null, null), BANK);
        var id = sql.queryForObject("select event_id from payment.account_operation_outbox", UUID.class);
        @SuppressWarnings("unchecked") KafkaTemplate<String, String> broker = mock(KafkaTemplate.class);
        when(broker.send(anyString(), anyString(), anyString()))
                .thenReturn(CompletableFuture.failedFuture(new IllegalStateException("broker down")))
                .thenThrow(new IllegalStateException("broker down"));
        var failing = new AccountOperationPublisher(events, broker, TOPIC, 10, 1000);
        failing.publish();
        assertThat(states()).containsExactly("PENDING");
        failing.publish();
        verify(broker, times(1)).send(anyString(), anyString(), anyString());
        makeDue(); failing.publish();
        assertThat(sql.queryForObject("select attempts from payment.account_operation_outbox", Integer.class)).isEqualTo(2);
        makeDue(); publisher.publish();
        assertThat(consume()).singleElement().satisfies(record -> assertThat(parse(record).getEventId()).isEqualTo(id.toString()));
        assertThat(states()).containsExactly("PUBLISHED");
    }

    @Test void anExpiredLeaseIsReclaimedAndItsFormerOwnerCannotSettle() {
        bank.record(command("lease", null, null, null), BANK);
        var lost = events.claim(10, Duration.ofMinutes(1));
        assertThat(lost).hasSize(1);
        assertThat(events.claim(10, Duration.ofMinutes(1))).isEmpty();
        sql.update("update payment.account_operation_outbox set lease_until = now() - interval '1 second'");
        var current = events.claim(10, Duration.ofMinutes(1));
        assertThat(current).hasSize(1);
        events.settle(lost, Set.of(lost.getFirst().eventId()));
        assertThat(states()).containsExactly("LEASED");
        events.settle(current, Set.of(current.getFirst().eventId()));
        assertThat(states()).containsExactly("PUBLISHED");
    }

    @Test void migrationQueuesMovementsRecordedBeforeEventsExisted() {
        sql.execute("CREATE DATABASE legacy");
        var url = DATABASE.getJdbcUrl().replace("/" + DATABASE.getDatabaseName(), "/legacy");
        var flyway = Flyway.configure().dataSource(url, DATABASE.getUsername(), DATABASE.getPassword()).schemas("payment").defaultSchema("payment");
        flyway.target("5").load().migrate();
        var legacy = new JdbcTemplate(new org.springframework.jdbc.datasource.DriverManagerDataSource(url, DATABASE.getUsername(), DATABASE.getPassword()));
        legacy.update("insert into payment.account_operations (client_id, account_id, bank_operation_id, direction, amount_minor, currency, "
                + "occurred_at, fingerprint, recorded_at, recorded_by) values (?, ?, 'old', 'INCOMING', 1, 'UAH', now(), ?, now(), 'bank')",
                CLIENT, account, "0".repeat(64));
        flyway.target("6").load().migrate();
        assertThat(legacy.queryForObject("select count(*) from payment.account_operation_outbox o join payment.account_operations a "
                + "using (operation_id) where o.state = 'PENDING' and a.bank_operation_id = 'old'", Long.class)).isEqualTo(1);
    }

    private void makeDue() { sql.update("update payment.account_operation_outbox set available_at = now() - interval '1 second'"); }
    private List<String> states() { return sql.queryForList("select state from payment.account_operation_outbox", String.class); }
    private AccountOperationCommand command(String bankId, LocalDate booking, String taxId, String document) {
        return new AccountOperationCommand(CLIENT, account, bankId, OperationDirection.INCOMING, 12345L, "UAH",
                Instant.parse("2026-10-11T22:30:00.123456Z"), "UA713223130000026000999010090", "ТОВ \"Контрагент\"",
                "Оплата за договором № 1", null, booking, null, taxId, document);
    }
    private static AccountOperationEvent parse(ConsumerRecord<String, String> record) {
        try {
            assertThat(record.value().getBytes(StandardCharsets.UTF_8).length).isLessThan(65536);
            var event = AccountOperationEvent.newBuilder();
            JsonFormat.parser().merge(record.value(), event);
            return event.build();
        } catch (com.google.protobuf.InvalidProtocolBufferException failure) { throw new AssertionError(failure); }
    }
    /** Everything currently in the topic for this test's account. */
    private List<ConsumerRecord<String, String>> consume() {
        try (var consumer = new KafkaConsumer<>(Map.<String, Object>of("bootstrap.servers", KAFKA.getBootstrapServers()),
                new StringDeserializer(), new StringDeserializer())) {
            var partitions = consumer.partitionsFor(TOPIC).stream().map(info -> new TopicPartition(TOPIC, info.partition())).toList();
            consumer.assign(partitions);
            consumer.seekToBeginning(partitions);
            var end = consumer.endOffsets(partitions);
            var records = new ArrayList<ConsumerRecord<String, String>>();
            long deadline = System.nanoTime() + Duration.ofSeconds(15).toNanos();
            while (partitions.stream().anyMatch(partition -> consumer.position(partition) < end.get(partition))) {
                assertThat(System.nanoTime()).isLessThan(deadline);
                consumer.poll(Duration.ofMillis(200)).forEach(records::add);
            }
            return records.stream().filter(record -> record.key().equals(account.toString())).toList();
        }
    }
}
