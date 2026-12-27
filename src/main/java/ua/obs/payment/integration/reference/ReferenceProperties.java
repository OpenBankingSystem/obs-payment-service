package ua.obs.payment.integration.reference;

import java.util.stream.Stream;
import org.springframework.boot.context.properties.ConfigurationProperties;

@ConfigurationProperties("payment.reference")
public record ReferenceProperties(String address, String certificate, String privateKey, String ca, long deadlineMs) {
    public ReferenceProperties {
        long present = Stream.of(address, certificate, privateKey, ca).filter(ReferenceProperties::present).count();
        if (present != 0 && present != 4) throw new IllegalArgumentException("Configure the reference data address and all mTLS material together");
        if (deadlineMs == 0) deadlineMs = 1000;
        if (deadlineMs < 100 || deadlineMs > 10_000) throw new IllegalArgumentException("payment.reference.deadline-ms must be between 100 and 10000");
    }
    boolean configured() { return present(address); }
    private static boolean present(String value) { return value != null && !value.isBlank(); }
}
