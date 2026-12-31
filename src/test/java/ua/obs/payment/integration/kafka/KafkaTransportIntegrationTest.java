package ua.obs.payment.integration.kafka;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.io.ByteArrayOutputStream;
import java.net.ServerSocket;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.KeyFactory;
import java.security.KeyStore;
import java.security.cert.Certificate;
import java.security.cert.CertificateFactory;
import java.security.spec.PKCS8EncodedKeySpec;
import java.util.Base64;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.TimeUnit;
import org.apache.kafka.clients.admin.Admin;
import org.apache.kafka.clients.admin.NewTopic;
import org.apache.kafka.common.acl.AccessControlEntry;
import org.apache.kafka.common.acl.AclBinding;
import org.apache.kafka.common.acl.AclOperation;
import org.apache.kafka.common.acl.AclPermissionType;
import org.apache.kafka.common.errors.SslAuthenticationException;
import org.apache.kafka.common.errors.TopicAuthorizationException;
import org.apache.kafka.common.resource.PatternType;
import org.apache.kafka.common.resource.ResourcePattern;
import org.apache.kafka.common.resource.ResourceType;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.springframework.boot.SpringBootConfiguration;
import org.springframework.boot.WebApplicationType;
import org.springframework.boot.builder.SpringApplicationBuilder;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.boot.kafka.autoconfigure.KafkaProperties;
import org.testcontainers.containers.GenericContainer;
import org.testcontainers.containers.wait.strategy.Wait;
import org.testcontainers.images.builder.Transferable;
import ua.obs.payment.testsupport.TlsTestMaterial;

/** A broker as production must run it: TLS only, client certificates required, everything not granted is denied. */
class KafkaTransportIntegrationTest {
    private static final String OPERATIONS = "obs.payment.account-operations.v1", BALANCES = "obs.account.day-balances.v1";
    private static final String PASSWORD = "test-only";
    private static TlsTestMaterial pki;
    private static GenericContainer<?> broker;
    private static String address;

    @SpringBootConfiguration
    @EnableConfigurationProperties(KafkaProperties.class)
    static class Application { }

    @BeforeAll static void start() throws Exception {
        pki = new TlsTestMaterial();
        var server = pki.leaf("broker");
        int port;
        try (var free = new ServerSocket(0)) { port = free.getLocalPort(); }
        address = "localhost:" + port;
        var settings = new HashMap<String, String>();
        settings.put("KAFKA_NODE_ID", "1");
        settings.put("KAFKA_PROCESS_ROLES", "broker,controller");
        settings.put("KAFKA_LISTENERS", "SSL://:9093,CONTROLLER://localhost:9094");
        settings.put("KAFKA_ADVERTISED_LISTENERS", "SSL://" + address);
        settings.put("KAFKA_INTER_BROKER_LISTENER_NAME", "SSL");
        settings.put("KAFKA_CONTROLLER_LISTENER_NAMES", "CONTROLLER");
        settings.put("KAFKA_LISTENER_SECURITY_PROTOCOL_MAP", "CONTROLLER:PLAINTEXT,SSL:SSL");
        settings.put("KAFKA_CONTROLLER_QUORUM_VOTERS", "1@localhost:9094");
        settings.put("KAFKA_OFFSETS_TOPIC_REPLICATION_FACTOR", "1");
        settings.put("KAFKA_TRANSACTION_STATE_LOG_REPLICATION_FACTOR", "1");
        settings.put("KAFKA_TRANSACTION_STATE_LOG_MIN_ISR", "1");
        settings.put("KAFKA_AUTO_CREATE_TOPICS_ENABLE", "false");
        settings.put("KAFKA_AUTHORIZER_CLASS_NAME", "org.apache.kafka.metadata.authorizer.StandardAuthorizer");
        settings.put("KAFKA_ALLOW_EVERYONE_IF_NO_ACL_FOUND", "false");
        settings.put("KAFKA_SUPER_USERS", "User:CN=kafka-admin;User:CN=broker;User:ANONYMOUS");
        settings.put("KAFKA_SSL_CLIENT_AUTH", "required");
        settings.put("KAFKA_SSL_KEYSTORE_FILENAME", "broker.p12");
        settings.put("KAFKA_SSL_KEYSTORE_TYPE", "PKCS12");
        settings.put("KAFKA_SSL_KEYSTORE_CREDENTIALS", "password");
        settings.put("KAFKA_SSL_KEY_CREDENTIALS", "password");
        settings.put("KAFKA_SSL_TRUSTSTORE_FILENAME", "ca.p12");
        settings.put("KAFKA_SSL_TRUSTSTORE_TYPE", "PKCS12");
        settings.put("KAFKA_SSL_TRUSTSTORE_CREDENTIALS", "password");
        broker = new GenericContainer<>("apache/kafka-native:3.8.0")
                .withEnv(settings)
                .withCopyToContainer(Transferable.of(store(server), 0644), "/etc/kafka/secrets/broker.p12")
                .withCopyToContainer(Transferable.of(store(null), 0644), "/etc/kafka/secrets/ca.p12")
                .withCopyToContainer(Transferable.of(PASSWORD, 0644), "/etc/kafka/secrets/password")
                .withStartupTimeout(java.time.Duration.ofSeconds(30)).withStartupAttempts(1)
                .waitingFor(Wait.forLogMessage(".*Kafka Server started.*", 1));
        // The advertised address must be known before the start, so the port is chosen here.
        broker.setPortBindings(List.of(port + ":9093"));
        broker.start();
        try (var admin = Admin.create(producer("kafka-admin"))) {
            admin.createTopics(List.of(new NewTopic(OPERATIONS, 1, (short) 1), new NewTopic(BALANCES, 1, (short) 1))).all().get(30, TimeUnit.SECONDS);
            admin.createAcls(List.of(new AclBinding(new ResourcePattern(ResourceType.TOPIC, OPERATIONS, PatternType.LITERAL),
                    new AccessControlEntry("User:CN=obs-payment-service", "*", AclOperation.WRITE, AclPermissionType.ALLOW)))).all().get(30, TimeUnit.SECONDS);
        }
    }

    @AfterAll static void stop() throws Exception {
        if (broker != null) broker.stop();
        pki.close();
    }

    @Test void theWorkloadCertificatePublishesOnlyToItsOwnTopic() throws Exception {
        assertThat(send("obs-payment-service", OPERATIONS)).isZero();
        assertThatThrownBy(() -> send("obs-payment-service", BALANCES)).hasRootCauseInstanceOf(TopicAuthorizationException.class);
        assertThatThrownBy(() -> send("obs-ticket-service", OPERATIONS)).hasRootCauseInstanceOf(TopicAuthorizationException.class);
    }

    @Test void theBrokerRefusesAClientWithoutACertificate() throws Exception {
        var settings = producer("obs-payment-service");
        settings.keySet().removeIf(name -> name.startsWith("ssl.keystore"));
        settings.put("max.block.ms", 5000);
        try (var admin = Admin.create(settings)) {
            assertThatThrownBy(() -> admin.listTopics().names().get(20, TimeUnit.SECONDS)).hasRootCauseInstanceOf(javax.net.ssl.SSLException.class)
                    .hasStackTraceContaining(SslAuthenticationException.class.getSimpleName());
        }
    }

    /** The broker image wants password-protected stores: its key with the certificate, or only the authority. */
    private static byte[] store(TlsTestMaterial.Leaf leaf) throws Exception {
        var store = KeyStore.getInstance("PKCS12");
        store.load(null);
        if (leaf == null) store.setCertificateEntry("ca", certificate(pki.authority));
        else {
            var key = Base64.getMimeDecoder().decode(Files.readString(leaf.key()).replaceAll("-----[A-Z ]+-----", ""));
            store.setKeyEntry("broker", KeyFactory.getInstance("RSA").generatePrivate(new PKCS8EncodedKeySpec(key)), PASSWORD.toCharArray(),
                    new Certificate[] {certificate(leaf.certificate()), certificate(pki.authority)});
        }
        var content = new ByteArrayOutputStream();
        store.store(content, PASSWORD.toCharArray());
        return content.toByteArray();
    }

    private static Certificate certificate(Path file) throws Exception {
        try (var input = Files.newInputStream(file)) { return CertificateFactory.getInstance("X.509").generateCertificate(input); }
    }

    private static long send(String workload, String topic) throws Exception {
        var factory = ReliableProducers.factory(properties(workload), 10_000);
        try (var producer = factory.createProducer()) {
            return producer.send(new org.apache.kafka.clients.producer.ProducerRecord<>(topic, "key", "value")).get(20, TimeUnit.SECONDS).offset();
        } finally { factory.destroy(); }
    }

    private static Map<String, Object> producer(String workload) throws Exception { return properties(workload).buildProducerProperties(); }

    /** The service's own application.yml and the policy from obs-tls, started without the test profile. */
    private static KafkaProperties properties(String workload) throws Exception {
        var leaf = pki.leaf(workload);
        try (var context = new SpringApplicationBuilder(Application.class).web(WebApplicationType.NONE).run("--spring.profiles.active=production",
                "--spring.main.lazy-initialization=true", "--AUDIT_KAFKA_BOOTSTRAP_SERVERS=" + address, "--PAYMENT_TLS_CERTIFICATE=" + leaf.certificate(),
                "--PAYMENT_TLS_PRIVATE_KEY=" + leaf.key(), "--PAYMENT_TLS_CA=" + pki.authority)) {
            assertThat(context.getEnvironment().getProperty("spring.kafka.properties.security.protocol")).isEqualTo("SSL");
            return context.getBean(KafkaProperties.class);
        }
    }
}
