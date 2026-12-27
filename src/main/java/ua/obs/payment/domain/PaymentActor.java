package ua.obs.payment.domain;
import java.util.UUID;
import com.fasterxml.jackson.annotation.JsonIgnore;
/** Token is transient and must never be stored or logged. */
public record PaymentActor(UUID userId, UUID profileId, UUID clientId, @JsonIgnore String token, String workload, UUID sessionId) {
    public PaymentActor(UUID userId, UUID profileId, UUID clientId, String token, String workload) {
        this(userId, profileId, clientId, token, workload, null);
    }
    public String auditCaller() { return workload + "/user/" + userId; }
    @Override public String toString() { return "PaymentActor[userId=" + userId + ", clientId=" + clientId + "]"; }
}
