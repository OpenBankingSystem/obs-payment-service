package ua.obs.payment.integration.bank;

import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.boot.context.properties.bind.DefaultValue;

@ConfigurationProperties("payment.bank")
public record BankProperties(String address, String certificate, String privateKey, String ca,
                             @DefaultValue("1500") long deadlineMs) {}
