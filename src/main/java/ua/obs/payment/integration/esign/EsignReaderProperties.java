package ua.obs.payment.integration.esign;

import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.boot.context.properties.bind.DefaultValue;

@ConfigurationProperties("payment.esign")
public record EsignReaderProperties(String address, String certificate, String privateKey, String ca,
                                    @DefaultValue("1500") long deadlineMs,
                                    @DefaultValue("16777216") int maxResponseBytes) {}
