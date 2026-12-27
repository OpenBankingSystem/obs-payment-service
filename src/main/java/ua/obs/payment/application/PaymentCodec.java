package ua.obs.payment.application;

import org.springframework.stereotype.Component;
import tools.jackson.databind.ObjectMapper;
import ua.obs.payment.domain.*;
import java.io.*;
import java.lang.reflect.RecordComponent;
import java.nio.charset.StandardCharsets;
import java.security.*;
import java.util.*;

/** Versioned, length-prefixed UTF-8 canonical encoding independent of JSON property order or mapper options. */
@Component
public class PaymentCodec {
    private final ObjectMapper json;
    public PaymentCodec(ObjectMapper json) { this.json = json; }
    public String json(Object value) { return json.writeValueAsString(value); }
    public PaymentData data(String value) { return json.readValue(value, PaymentData.class); }
    public StandingOrderData standingOrder(String value) { return json.readValue(value, StandingOrderData.class); }
    public PaymentImport imported(String value) { return json.readValue(value, PaymentImport.class); }
    public ContractorDetails contractor(String value) { return json.readValue(value, ContractorDetails.class); }
    public PayoutReport payout(String value) { return json.readValue(value, PayoutReport.class); }
    public BeneficiaryDetails beneficiary(String value) { return json.readValue(value, BeneficiaryDetails.class); }
    public PaymentSnapshot snapshot(String value) { return json.readValue(value, PaymentSnapshot.class); }
    public PaymentSnapshot snapshot(ua.obs.payment.persistence.PaymentEntity payment) { return payment.snapshot(data(payment.getInstruction())); }
    public String hash(Object value) {
        try {
            var bytes = new ByteArrayOutputStream(); var out = new DataOutputStream(bytes);
            string(out, "obs-payment-canonical-v1"); encode(out, value);
            return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(bytes.toByteArray()));
        } catch (IOException | ReflectiveOperationException | NoSuchAlgorithmException e) { throw new IllegalStateException("Cannot encode payment", e); }
    }
    private static void encode(DataOutputStream out, Object value) throws IOException, ReflectiveOperationException {
        if (value == null) { out.writeByte(0); return; }
        if (value instanceof List<?> values) { out.writeByte(1); out.writeInt(values.size()); for (var entry : values) encode(out, entry); return; }
        if (value.getClass().isRecord()) {
            out.writeByte(2); string(out, value.getClass().getSimpleName());
            var fields = value.getClass().getRecordComponents();
            // Absent additions retain existing signatures and idempotency fingerprints.
            if (value instanceof PaymentData data) {
                fields = Arrays.stream(fields).filter(field -> !("regulatory".equals(field.getName()) && data.regulatory() == null)
                        && !("domestic".equals(field.getName()) && data.domestic() == null)).toArray(RecordComponent[]::new);
            }
            if (value instanceof AccountOperationCommand command) {
                fields = Arrays.stream(fields).filter(field -> !("bookingDate".equals(field.getName()) && command.bookingDate() == null)
                        && !("valueDate".equals(field.getName()) && command.valueDate() == null)
                        && !("counterpartyTaxId".equals(field.getName()) && command.counterpartyTaxId() == null)
                        && !("documentNumber".equals(field.getName()) && command.documentNumber() == null)).toArray(RecordComponent[]::new);
            }
            Arrays.sort(fields, Comparator.comparing(RecordComponent::getName));
            out.writeInt(fields.length);
            for (var field : fields) { string(out, field.getName()); field.getAccessor().setAccessible(true); encode(out, field.getAccessor().invoke(value)); }
            return;
        }
        out.writeByte(3); string(out, value instanceof Enum<?> e ? e.name() : value.toString());
    }
    private static void string(DataOutputStream out, String text) throws IOException { var value = text.getBytes(StandardCharsets.UTF_8); out.writeInt(value.length); out.write(value); }
}
