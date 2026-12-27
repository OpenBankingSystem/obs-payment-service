package ua.obs.payment.integration.antifraud;

import java.util.stream.Stream;
import org.springframework.boot.context.properties.ConfigurationProperties;

/** Without an address no payment can be submitted. */
@ConfigurationProperties("payment.anti-fraud")
public record AntiFraudProperties(String address, String certificate, String privateKey, String ca, long deadlineMs) {
    public AntiFraudProperties {
        long present = Stream.of(address, certificate, privateKey, ca).filter(AntiFraudProperties::present).count();
        if (present != 0 && present != 4) throw new IllegalArgumentException("Configure the anti-fraud address and all mTLS material together");
        if (deadlineMs == 0) deadlineMs = 1500;
        if (deadlineMs < 100 || deadlineMs > 10_000) throw new IllegalArgumentException("payment.anti-fraud.deadline-ms must be between 100 and 10000");
    }
    boolean configured() { return present(address); }
    private static boolean present(String value) { return value != null && !value.isBlank(); }
}
