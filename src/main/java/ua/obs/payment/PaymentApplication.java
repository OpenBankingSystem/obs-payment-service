package ua.obs.payment;
import org.springframework.boot.SpringApplication;
import org.springframework.boot.autoconfigure.SpringBootApplication;
import org.springframework.boot.context.properties.ConfigurationPropertiesScan;
import org.springframework.scheduling.annotation.EnableScheduling;
import ua.obs.tls.HybridTls;
@SpringBootApplication
@ConfigurationPropertiesScan
@EnableScheduling
public class PaymentApplication {
    @org.springframework.context.annotation.Bean
    public java.time.Clock paymentClock() { return java.time.Clock.systemUTC(); }
    public static void main(String[] args) {
        HybridTls.require();
        SpringApplication.run(PaymentApplication.class, args);
    }
}
