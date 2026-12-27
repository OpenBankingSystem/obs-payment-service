package ua.obs.payment.domain;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.core.env.Environment;
import org.springframework.core.env.Profiles;
import org.springframework.stereotype.Component;

@Component
public final class PaymentTestSigningPolicy {
    private final boolean enabled;
    public PaymentTestSigningPolicy(@Value("${payment.test-signing.enabled:false}") boolean enabled, Environment environment) {
        if (enabled && (!environment.acceptsProfiles(Profiles.of("dev", "test"))
                || environment.acceptsProfiles(Profiles.of("prod", "production"))))
            throw new IllegalArgumentException("Test signing requires only a dev/test environment");
        this.enabled=enabled;
    }
    public boolean enabled() { return enabled; }
    public void requireEnabled() { if (!enabled) throw new PaymentProblem(409,"TEST_SIGNING_DISABLED"); }
    public void checkReference(String reference) {
        if (reference != null && reference.startsWith("esign-test:")) requireEnabled();
    }
}
