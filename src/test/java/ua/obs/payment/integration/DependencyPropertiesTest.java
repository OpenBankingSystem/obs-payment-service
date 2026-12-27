package ua.obs.payment.integration;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.Map;
import org.junit.jupiter.api.Test;
import org.springframework.boot.context.properties.bind.Binder;
import org.springframework.boot.context.properties.source.MapConfigurationPropertySource;

class DependencyPropertiesTest {
    @Test
    void bindsSeparateReaderCredentialsThroughTheCanonicalConstructor() {
        var source = new MapConfigurationPropertySource(Map.of(
                "payment.dependencies.account", "localhost:19098",
                "payment.dependencies.certificate", "delegated.crt",
                "payment.dependencies.account-reader-certificate", "bank-reader.crt"));
        var config = new Binder(source).bind("payment.dependencies", DependencyProperties.class).orElseThrow(IllegalStateException::new);
        assertThat(config.account()).isEqualTo("localhost:19098");
        assertThat(config.certificate()).isEqualTo("delegated.crt");
        assertThat(config.accountReaderCertificate()).isEqualTo("bank-reader.crt");
    }
}
