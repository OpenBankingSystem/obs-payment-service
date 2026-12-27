package ua.obs.payment.integration.compliance;

import java.util.stream.Stream;
import org.springframework.boot.context.properties.ConfigurationProperties;

/** An absent endpoint keeps reads available but blocks payments requiring sanctions screening. */
@ConfigurationProperties("payment.compliance")
public record ComplianceProperties(String address, String certificate, String privateKey, String ca, long deadlineMs) {
    public ComplianceProperties {
        long present = Stream.of(address, certificate, privateKey, ca).filter(ComplianceProperties::present).count();
        if (present != 0 && present != 4) throw new IllegalArgumentException("Configure the compliance address and all mTLS material together");
        if (deadlineMs == 0) deadlineMs = 3000;
        if (deadlineMs < 100 || deadlineMs > 10_000) throw new IllegalArgumentException("payment.compliance.deadline-ms must be between 100 and 10000");
    }
    boolean configured() { return present(address); }
    private static boolean present(String value) { return value != null && !value.isBlank(); }
}
