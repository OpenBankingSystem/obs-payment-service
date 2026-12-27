package ua.obs.payment.integration.reference;

import io.grpc.ManagedChannel;
import io.grpc.StatusRuntimeException;
import io.grpc.netty.GrpcSslContexts;
import io.grpc.netty.NettyChannelBuilder;
import java.io.File;
import java.math.BigDecimal;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDate;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.TimeUnit;
import java.util.function.Predicate;
import java.util.function.Supplier;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import ua.obs.payment.integration.referencewire.*;

/**
 * mTLS client of obs-reference-data-service. Answers are cached briefly; an outage yields UNAVAILABLE at once for a few
 * seconds, so that payment validation does not wait for every field.
 */
public final class GrpcPaymentReferenceData implements PaymentReferenceData, AutoCloseable {
    private static final Logger log = LoggerFactory.getLogger(GrpcPaymentReferenceData.class);
    private static final Duration FRESH = Duration.ofMinutes(5);
    private static final Duration PAUSE = Duration.ofSeconds(5);
    private static final int CACHE_LIMIT = 20_000;
    private record Cached(Object value, Instant until) { }
    private final PaymentReferenceData baseline = new StubPaymentReferenceData();
    private final Map<Object, Cached> cache = new ConcurrentHashMap<>();
    private final ManagedChannel channel;
    private final long deadlineMs;
    private final Clock clock;
    private volatile Instant pausedUntil = Instant.EPOCH;

    public GrpcPaymentReferenceData(ReferenceProperties properties, Clock clock) {
        this.clock = clock;
        deadlineMs = properties.deadlineMs();
        try {
            channel = NettyChannelBuilder.forTarget(properties.address()).sslContext(GrpcSslContexts.forClient()
                    .trustManager(new File(properties.ca())).keyManager(new File(properties.certificate()), new File(properties.privateKey())).build()).build();
        } catch (Exception invalid) { throw new IllegalStateException("Invalid reference data mTLS configuration", invalid); }
    }

    // ISO identifiers and minor units come from the JDK; the National Bank's directory does not carry minor units.
    @Override public Optional<CurrencyDefinition> currency(String code) { return baseline.currency(code); }
    @Override public boolean countryExists(String code) { return baseline.countryExists(code); }

    @Override public Optional<Integer> ibanLength(String country) {
        var found = lookup(List.of(new Key("iban_countries", country)));
        return found == null || found.getFirst().getStatus() != ua.obs.payment.integration.referencewire.LookupStatus.LOOKUP_STATUS_FOUND ? Optional.empty()
                : Optional.of(Integer.valueOf(found.getFirst().getEntry().getAttributesOrThrow("LENGTH")));
    }
    /** Only operating participants of settlements: a bank in liquidation cannot be credited. */
    @Override public LookupStatus bankCode(String code) {
        return status(List.of(new Key("banks", code)), entry -> "true".equals(entry.getAttributesOrDefault("ACTIVE", "false")));
    }
    /** A head office is listed with or without the XXX branch suffix. */
    @Override public LookupStatus bic(String code) {
        var keys = code.length() == 8 ? List.of(new Key("bic", code), new Key("bic", code + "XXX"))
                : code.endsWith("XXX") ? List.of(new Key("bic", code), new Key("bic", code.substring(0, 8))) : List.of(new Key("bic", code));
        return status(keys, entry -> true);
    }
    @Override public LookupStatus taxPaymentCode(String code) {
        return status(List.of(new Key("tax_payment_codes", code)), entry -> List.of(entry.getAttributesOrDefault("USED_BY", "").split(",")).contains("PAYER"));
    }
    @Override public LookupStatus swiftOperationCode(String code) { return status(List.of(new Key("kl_r040", code)), entry -> true); }

    @Override public LookupStatus nonWorkingDay(LocalDate day) { return status(List.of(new Key("non_working_days", day.toString())), entry -> true); }

    @Override public Optional<OfficialRate> officialRate(String currency, LocalDate asOf) {
        record RateKey(String currency, LocalDate asOf) { }
        var rates = cached(new RateKey(currency, asOf), () -> client().getOfficialRates(GetOfficialRatesRequest.newBuilder()
                .setDate(asOf.toString()).addCurrencies(currency).build()));
        if (rates == null) return Optional.empty();
        return rates.getRatesList().stream().filter(rate -> rate.getCurrency().equals(currency)).findFirst()
                .map(rate -> new OfficialRate(currency, LocalDate.parse(rates.getDate()), new BigDecimal(rate.getUahPerUnit())));
    }

    @Override public boolean stub() { return false; }

    private record Key(String directory, String code) { }

    private LookupStatus status(List<Key> keys, Predicate<Entry> usable) {
        var results = lookup(keys);
        if (results == null) return LookupStatus.UNAVAILABLE;
        boolean unavailable = false;
        for (var result : results) switch (result.getStatus()) {
            case LOOKUP_STATUS_FOUND -> { if (result.getEntry().getActive() && usable.test(result.getEntry())) return LookupStatus.FOUND; }
            case LOOKUP_STATUS_NOT_FOUND -> { }
            default -> unavailable = true;
        }
        return unavailable ? LookupStatus.UNAVAILABLE : LookupStatus.NOT_FOUND;
    }

    private List<LookupResult> lookup(List<Key> keys) {
        return cached(keys, () -> {
            var request = LookupEntriesRequest.newBuilder();
            for (var key : keys) request.addKeys(EntryKey.newBuilder().setDirectory(key.directory()).setCode(key.code()));
            var results = client().lookupEntries(request.build()).getResultsList();
            if (results.size() != keys.size()) throw new IllegalStateException("INVALID_REFERENCE_RESPONSE");
            return results;
        });
    }

    /** Null when the service cannot answer; failures are never cached as answers. */
    @SuppressWarnings("unchecked")
    private <T> T cached(Object key, Supplier<T> request) {
        var now = clock.instant();
        var known = cache.get(key);
        if (known != null && known.until().isAfter(now)) return (T) known.value();
        if (pausedUntil.isAfter(now)) return null;
        try {
            var value = request.get();
            if (cache.size() >= CACHE_LIMIT) cache.clear();
            cache.put(key, new Cached(value, now.plus(FRESH)));
            return value;
        } catch (StatusRuntimeException failure) {
            switch (failure.getStatus().getCode()) {
                // The service works but has no data for this question.
                case NOT_FOUND, INVALID_ARGUMENT -> { }
                default -> {
                    pausedUntil = now.plus(PAUSE);
                    log.warn("Reference data unavailable: {}", failure.getStatus().getCode());
                }
            }
            return null;
        } catch (IllegalStateException invalid) {
            log.error("Reference data response rejected");
            return null;
        }
    }

    private ReferenceDataServiceGrpc.ReferenceDataServiceBlockingStub client() {
        return ReferenceDataServiceGrpc.newBlockingStub(channel).withDeadlineAfter(deadlineMs, TimeUnit.MILLISECONDS);
    }
    @Override public void close() { channel.shutdownNow(); }
}
