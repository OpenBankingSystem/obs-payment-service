package ua.obs.payment.integration;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.boot.context.properties.bind.ConstructorBinding;
@ConfigurationProperties("payment.dependencies")
public record DependencyProperties(String auth, String access, String account, String certificate, String privateKey, String ca,
        String accountReaderCertificate, String accountReaderPrivateKey, String accountReaderCa) {
    @ConstructorBinding
    public DependencyProperties {}
    public DependencyProperties(String auth, String access, String account, String certificate, String privateKey, String ca) {
        this(auth, access, account, certificate, privateKey, ca, null, null, null);
    }
}
