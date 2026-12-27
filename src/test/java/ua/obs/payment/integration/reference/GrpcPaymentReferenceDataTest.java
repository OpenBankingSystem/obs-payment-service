package ua.obs.payment.integration.reference;

import io.grpc.Server;
import io.grpc.Status;
import io.grpc.netty.GrpcSslContexts;
import io.grpc.netty.NettyServerBuilder;
import io.grpc.stub.StreamObserver;
import io.netty.handler.ssl.ClientAuth;
import java.math.BigDecimal;
import java.time.*;
import java.util.*;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.*;
import ua.obs.payment.integration.reference.PaymentReferenceData.LookupStatus;
import ua.obs.payment.integration.referencewire.*;
import ua.obs.payment.testsupport.TlsTestMaterial;

import static org.assertj.core.api.Assertions.*;

class GrpcPaymentReferenceDataTest {
    private static final LocalDate DATE = LocalDate.of(2026, 12, 27);
    private static final Map<String, Entry> ENTRIES = Map.of(
            "banks/322001", entry(true, "ACTIVE", "true"), "banks/300012", entry(true, "ACTIVE", "false"), "banks/300999", entry(false, "ACTIVE", "true"),
            "kl_r040/2507", entry(true, "R041", "2"), "kl_r040/1111", entry(false, "R041", "2"), "bic/COBADEFFXXX", entry(true, "COUNTRY", "DE"),
            "tax_payment_codes/101", entry(true, "USED_BY", "PAYER"), "tax_payment_codes/107", entry(true, "USED_BY", "AUTHORITY"),
            "tax_payment_codes/058", entry(true, "USED_BY", "PAYER,AUTHORITY"), "iban_countries/DE", entry(true, "LENGTH", "22"));
    private static TlsTestMaterial tls;
    private static Server server;
    private static ReferenceProperties properties;
    private static final AtomicInteger CALLS = new AtomicInteger();
    private static volatile Status failure;
    private static volatile String missing;
    private volatile Instant now = Instant.parse("2026-12-27T10:00:00Z");
    private GrpcPaymentReferenceData reference;

    @BeforeAll static void start() throws Exception {
        tls = new TlsTestMaterial();
        var serverLeaf = tls.leaf("reference", "spiffe://obs.test/reference-data"); var client = tls.leaf("payment", "spiffe://obs.test/payment");
        server = NettyServerBuilder.forPort(0).sslContext(GrpcSslContexts.forServer(serverLeaf.certificate().toFile(), serverLeaf.key().toFile())
                .trustManager(tls.authority.toFile()).clientAuth(ClientAuth.REQUIRE).build()).addService(new ReferenceDataServiceGrpc.ReferenceDataServiceImplBase() {
            @Override public void lookupEntries(LookupEntriesRequest request, StreamObserver<LookupEntriesResponse> observer) {
                CALLS.incrementAndGet();
                if (failure != null) { observer.onError(failure.asRuntimeException()); return; }
                var response = LookupEntriesResponse.newBuilder();
                for (var key : request.getKeysList()) {
                    var entry = ENTRIES.get(key.getDirectory() + "/" + key.getCode());
                    var result = LookupResult.newBuilder().setKey(key).setStatus(key.getDirectory().equals(missing) ? ua.obs.payment.integration.referencewire.LookupStatus.LOOKUP_STATUS_UNAVAILABLE
                            : entry == null ? ua.obs.payment.integration.referencewire.LookupStatus.LOOKUP_STATUS_NOT_FOUND : ua.obs.payment.integration.referencewire.LookupStatus.LOOKUP_STATUS_FOUND);
                    if (entry != null) result.setEntry(entry);
                    response.addResults(result);
                }
                observer.onNext(response.build()); observer.onCompleted();
            }
            @Override public void getOfficialRates(GetOfficialRatesRequest request, StreamObserver<OfficialRates> observer) {
                CALLS.incrementAndGet();
                if (failure != null) { observer.onError(failure.asRuntimeException()); return; }
                var response = OfficialRates.newBuilder().setDate("2026-12-25");
                if (request.getCurrencies(0).equals("USD")) response.addRates(OfficialRate.newBuilder().setCurrency("USD").setNumericCode("840").setUahPerUnit("44.9557"));
                observer.onNext(response.build()); observer.onCompleted();
            }
        }).build().start();
        properties = new ReferenceProperties("localhost:" + server.getPort(), client.certificate().toString(), client.key().toString(), tls.authority.toString(), 5000);
    }
    @AfterAll static void stop() throws Exception { server.shutdownNow(); tls.close(); }
    @BeforeEach void connect() {
        failure = null; missing = null; CALLS.set(0);
        reference = new GrpcPaymentReferenceData(properties, new Clock() {
            @Override public ZoneId getZone() { return ZoneOffset.UTC; }
            @Override public Clock withZone(ZoneId zone) { return this; }
            @Override public Instant instant() { return now; }
        });
    }
    @AfterEach void disconnect() { reference.close(); }

    @Test void onlyUsableCodesAreFound() {
        assertThat(reference.bankCode("322001")).isEqualTo(LookupStatus.FOUND);
        for (var code : List.of("300012", "300999", "000000")) assertThat(reference.bankCode(code)).as(code).isEqualTo(LookupStatus.NOT_FOUND);
        assertThat(reference.swiftOperationCode("2507")).isEqualTo(LookupStatus.FOUND);
        assertThat(reference.swiftOperationCode("1111")).isEqualTo(LookupStatus.NOT_FOUND);
        assertThat(reference.taxPaymentCode("101")).isEqualTo(LookupStatus.FOUND);
        assertThat(reference.taxPaymentCode("058")).isEqualTo(LookupStatus.FOUND);
        assertThat(reference.taxPaymentCode("107")).as("reserved for authorities").isEqualTo(LookupStatus.NOT_FOUND);
        for (var bic : List.of("COBADEFF", "COBADEFFXXX")) assertThat(reference.bic(bic)).as(bic).isEqualTo(LookupStatus.FOUND);
        assertThat(reference.bic("COBADEFF100")).isEqualTo(LookupStatus.NOT_FOUND);
        assertThat(reference.ibanLength("DE")).contains(22);
        assertThat(reference.ibanLength("US")).isEmpty();
        missing = "bic";
        assertThat(reference.bic("CHASUS33")).isEqualTo(LookupStatus.UNAVAILABLE);
    }

    @Test void ratesKeepTheDayTheyWereSetFor() {
        assertThat(reference.officialRate("USD", DATE)).contains(new PaymentReferenceData.OfficialRate("USD", LocalDate.of(2026, 12, 25), new BigDecimal("44.9557")));
        assertThat(reference.officialRate("ZZZ", DATE)).isEmpty();
    }

    @Test void answersAreCachedButOutagesOnlyPauseCalls() {
        reference.bankCode("322001"); reference.bankCode("322001");
        assertThat(CALLS).hasValue(1);
        failure = Status.UNAVAILABLE;
        assertThat(reference.bankCode("322001")).as("still fresh").isEqualTo(LookupStatus.FOUND);
        assertThat(reference.swiftOperationCode("2507")).isEqualTo(LookupStatus.UNAVAILABLE);
        assertThat(reference.officialRate("USD", DATE)).isEmpty();
        assertThat(CALLS).as("no second wait during the pause").hasValue(2);
        failure = null; now = now.plusSeconds(6);
        assertThat(reference.swiftOperationCode("2507")).isEqualTo(LookupStatus.FOUND);
        now = now.plusSeconds(301); failure = Status.UNAVAILABLE;
        assertThat(reference.bankCode("322001")).as("stale answers are not used").isEqualTo(LookupStatus.UNAVAILABLE);
    }

    @Test void partialConfigurationIsRefused() {
        assertThatThrownBy(() -> new ReferenceProperties("host:1", null, null, null, 0)).isInstanceOf(IllegalArgumentException.class);
        assertThat(new ReferenceProperties("", "", "", "", 0).configured()).isFalse();
    }

    private static Entry entry(boolean active, String attribute, String value) { return Entry.newBuilder().setActive(active).putAttributes(attribute, value).build(); }
}
