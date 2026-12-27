package ua.obs.payment.dispatch;

import com.google.protobuf.InvalidProtocolBufferException;
import com.google.protobuf.util.JsonFormat;
import java.time.Duration;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeUnit;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.kafka.core.KafkaTemplate;
import org.springframework.scheduling.annotation.Scheduled;
import ua.obs.payment.application.AccountOperationEvents;
import ua.obs.payment.transport.AccountOperationWireMapper;

/** Publishes posted movements for statements. Only a broker acknowledgment completes an event. */
public class AccountOperationPublisher {
    private static final Logger log = LoggerFactory.getLogger(AccountOperationPublisher.class);
    private static final JsonFormat.Printer JSON = JsonFormat.printer().omittingInsignificantWhitespace();
    private final AccountOperationEvents events;
    private final KafkaTemplate<String, String> kafka;
    private final String topic;
    private final int batchSize;
    private final long timeoutMillis;

    public AccountOperationPublisher(AccountOperationEvents events, KafkaTemplate<String, String> kafka, String topic,
            int batchSize, long timeoutMillis) {
        if (topic == null || topic.isBlank() || batchSize < 1 || batchSize > 1000 || timeoutMillis < 1000 || timeoutMillis > 60000)
            throw new IllegalArgumentException("Operation events need a topic, a batch of 1..1000 and a timeout of 1000..60000 ms");
        this.events = events; this.kafka = kafka; this.topic = topic; this.batchSize = batchSize; this.timeoutMillis = timeoutMillis;
    }

    @Scheduled(fixedDelayString = "${payment.operation-events.poll-interval-ms:1000}")
    public void publish() {
        try {
            // Bound each tick to avoid monopolizing a scheduler on a large backlog.
            for (int i = 0; i < 20; i++) if (!publishBatch()) return;
        } catch (RuntimeException failure) {
            // Leased rows become due again when the lease expires.
            log.error("Operation events relay unavailable: {}", failure.getClass().getSimpleName());
        }
    }

    /** Returns true when a full batch was acknowledged and more may be waiting. */
    private boolean publishBatch() {
        var claims = events.claim(batchSize, Duration.ofMillis(timeoutMillis + 30000));
        if (claims.isEmpty()) return false;
        Map<UUID, CompletableFuture<?>> sends = new LinkedHashMap<>();
        String error = null;
        for (var claim : claims) {
            String payload;
            try {
                payload = JSON.print(AccountOperationWireMapper.event(claim.eventId(), claim.operation()));
            } catch (InvalidProtocolBufferException | RuntimeException failure) {
                error = failure.getClass().getSimpleName();
                continue;
            }
            try {
                sends.put(claim.eventId(), kafka.send(topic, claim.operation().accountId().toString(), payload));
            } catch (RuntimeException failure) {
                // Each blocked send can take the whole timeout, so an unavailable broker ends the batch.
                error = failure.getClass().getSimpleName();
                break;
            }
        }
        var acknowledged = new HashSet<UUID>();
        long deadline = System.nanoTime() + TimeUnit.MILLISECONDS.toNanos(timeoutMillis);
        boolean interrupted = false;
        for (var send : sends.entrySet()) {
            try {
                send.getValue().get(Math.max(1L, deadline - System.nanoTime()), TimeUnit.NANOSECONDS);
                acknowledged.add(send.getKey());
            } catch (InterruptedException stopping) {
                interrupted = true; error = "INTERRUPTED";
                break;
            } catch (Exception failure) { error = failure.getClass().getSimpleName(); }
        }
        events.settle(claims, acknowledged);
        if (interrupted) Thread.currentThread().interrupt();
        // Movements, counterparties and broker messages do not belong in logs.
        if (error != null) log.warn("Operation events: {} of {} not acknowledged ({})", claims.size() - acknowledged.size(), claims.size(), error);
        return error == null && claims.size() == batchSize;
    }
}
