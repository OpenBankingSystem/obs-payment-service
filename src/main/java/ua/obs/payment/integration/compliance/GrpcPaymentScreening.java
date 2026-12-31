package ua.obs.payment.integration.compliance;

import io.grpc.ManagedChannel;
import io.grpc.StatusRuntimeException;
import io.grpc.netty.GrpcSslContexts;
import io.grpc.netty.NettyChannelBuilder;
import java.io.File;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.TimeUnit;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import ua.obs.payment.domain.PaymentData;
import ua.obs.payment.domain.PaymentProblem;
import ua.obs.payment.domain.PaymentType;
import ua.obs.payment.integration.compliancewire.Party;
import ua.obs.payment.integration.compliancewire.ScreenRequest;
import ua.obs.payment.integration.compliancewire.ScreeningServiceGrpc;
import ua.obs.payment.integration.compliancewire.ScreeningStatus;

/** Fails closed: without an answer the payment is not sent. */
final class GrpcPaymentScreening implements PaymentScreening, AutoCloseable {
    private static final Logger log = LoggerFactory.getLogger(GrpcPaymentScreening.class);
    private final ManagedChannel channel;
    private final long deadlineMs;

    GrpcPaymentScreening(ComplianceProperties properties) {
        deadlineMs = properties.deadlineMs();
        if (!properties.configured()) {
            log.warn("payment.compliance is not configured: payments requiring sanctions screening are blocked");
            channel = null;
            return;
        }
        try {
            channel = NettyChannelBuilder.forTarget(properties.address()).sslContext(GrpcSslContexts.forClient().trustManager(new File(properties.ca()))
                    .keyManager(new File(properties.certificate()), new File(properties.privateKey())).build()).build();
        } catch (Exception invalid) { throw new IllegalStateException("Invalid compliance mTLS configuration", invalid); }
    }

    @Override public void requireClear(UUID clientId, UUID paymentId, PaymentData data) {
        if (data == null || data.type() == null) throw unavailable();
        // Account ownership is checked by PaymentValidation. Only a transfer with no parties is exempt.
        if (data.type() == PaymentType.INTERNAL && data.sourceAccountId() != null && data.destinationAccountId() != null
                && !data.sourceAccountId().equals(data.destinationAccountId()) && data.beneficiary() == null
                && data.actualPayer() == null && data.actualBeneficiary() == null && data.swift() == null) return;
        if (channel == null) throw unavailable();
        var parties = parties(data);
        if (parties.isEmpty()) throw unavailable();
        ScreeningStatus status;
        try {
            var answer = ScreeningServiceGrpc.newBlockingStub(channel).withDeadlineAfter(deadlineMs, TimeUnit.MILLISECONDS).screen(ScreenRequest.newBuilder()
                    .setClientId(clientId.toString()).setSubjectType("PAYMENT").setSubjectId(paymentId.toString()).addAllParties(parties).build());
            status = answer.getStatus();
            if (status == ScreeningStatus.SCREENING_STATUS_CLEAR) {
                // A clearance must refer to a recorded screening in the compliance service.
                var id = UUID.fromString(answer.getScreeningId());
                if (!id.toString().equals(answer.getScreeningId()) || id.equals(new UUID(0, 0))) throw unavailable();
                return;
            }
        } catch (IllegalArgumentException malformed) {
            throw unavailable();
        } catch (StatusRuntimeException failure) {
            log.warn("Sanctions screening gave no answer: {}", failure.getStatus().getCode());
            throw unavailable();
        }
        if (status == ScreeningStatus.SCREENING_STATUS_REVIEW || status == ScreeningStatus.SCREENING_STATUS_BLOCKED) throw new PaymentProblem(409, "PAYMENT_UNDER_REVIEW");
        throw unavailable();
    }

    static List<Party> parties(PaymentData data) {
        var parties = new ArrayList<Party>();
        var bic = data.swift() == null ? null : data.swift().beneficiaryBic();
        party(parties, "beneficiary", data.beneficiary());
        if (data.beneficiary() != null) add(parties, "beneficiary_bank", data.beneficiary().bankName(), bic != null && bic.length() >= 6 ? bic.substring(4, 6) : null, bic);
        party(parties, "actual_payer", data.actualPayer());
        party(parties, "actual_beneficiary", data.actualBeneficiary());
        if (data.swift() != null) for (int i = 0; i < data.swift().correspondents().size(); i++) {
            var correspondent = data.swift().correspondents().get(i);
            add(parties, "correspondent_" + (i + 1), correspondent.bankName(), correspondent.country(), correspondent.bic());
        }
        return parties;
    }
    private static void party(List<Party> parties, String role, ua.obs.payment.domain.Party party) {
        if (party != null) add(parties, role, party.name(), party.country(), party.taxId());
    }
    private static void add(List<Party> parties, String role, String name, String country, String identifier) {
        if (name == null || name.isBlank()) return;
        var party = Party.newBuilder().setRole(role).setName(name);
        if (country != null && country.matches("[A-Z]{2}")) party.setCountry(country);
        if (identifier != null && !identifier.isBlank()) party.addIdentifiers(identifier);
        parties.add(party.build());
    }
    private static PaymentProblem unavailable() { return new PaymentProblem(503, "COMPLIANCE_UNAVAILABLE"); }
    @Override public void close() { if (channel != null) channel.shutdownNow(); }
}
