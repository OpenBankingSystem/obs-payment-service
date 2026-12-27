package ua.obs.payment.integration;

import io.grpc.ManagedChannel;
import io.grpc.Status;
import io.grpc.StatusRuntimeException;
import io.grpc.netty.GrpcSslContexts;
import io.grpc.netty.NettyChannelBuilder;
import jakarta.annotation.PreDestroy;
import java.io.File;
import java.util.UUID;
import java.util.concurrent.TimeUnit;
import org.springframework.stereotype.Component;
import ua.obs.payment.domain.*;
import ua.obs.payment.integration.authwire.AccessContextServiceGrpc;
import ua.obs.payment.integration.authwire.ResolveAccessContextRequest;
import ua.obs.payment.integration.accesswire.CorporateProfileAccessServiceGrpc;
import ua.obs.payment.integration.accesswire.CheckProfilePermissionRequest;
import ua.obs.payment.integration.accesswire.ListAccessibleProfilesRequest;
import ua.obs.payment.integration.accesswire.ResolveProfileAccessRequest;
import ua.obs.payment.integration.accountwire.*;

/** Consumer contracts only: no access to Auth, Access or Account databases. */
@Component
public final class GrpcPaymentAccess implements PaymentAccess {
    private final ExternalCalls calls;
    private ManagedChannel auth;
    private ManagedChannel access;
    private ManagedChannel account;
    private ManagedChannel accountReader;

    public GrpcPaymentAccess(DependencyProperties config, ExternalCalls calls) {
        this.calls = calls;
        boolean configured = present(config.auth()) || present(config.access()) || present(config.account())
                || present(config.certificate()) || present(config.privateKey()) || present(config.ca())
                || present(config.accountReaderCertificate()) || present(config.accountReaderPrivateKey()) || present(config.accountReaderCa());
        if (!configured) return;
        if (!present(config.auth()) || !present(config.access()) || !present(config.account())
                || !present(config.certificate()) || !present(config.privateKey()) || !present(config.ca())) {
            throw new IllegalArgumentException("Configure Auth, Access, Account and all dependency TLS material together");
        }
        try {
            var tls = GrpcSslContexts.forClient().trustManager(new File(config.ca()))
                    .keyManager(new File(config.certificate()), new File(config.privateKey())).build();
            auth = NettyChannelBuilder.forTarget(config.auth()).sslContext(tls).maxInboundMessageSize(16384).build();
            access = NettyChannelBuilder.forTarget(config.access()).sslContext(tls).maxInboundMessageSize(131072).build();
            account = NettyChannelBuilder.forTarget(config.account()).sslContext(tls).maxInboundMessageSize(65536).build();
            boolean readerConfigured = present(config.accountReaderCertificate()) || present(config.accountReaderPrivateKey()) || present(config.accountReaderCa());
            if (readerConfigured) {
                if (!present(config.accountReaderCertificate()) || !present(config.accountReaderPrivateKey()) || !present(config.accountReaderCa()))
                    throw new IllegalArgumentException("Configure all Account reader TLS material together");
                var readerTls = GrpcSslContexts.forClient().trustManager(new File(config.accountReaderCa()))
                        .keyManager(new File(config.accountReaderCertificate()), new File(config.accountReaderPrivateKey())).build();
                accountReader = NettyChannelBuilder.forTarget(config.account()).sslContext(readerTls).maxInboundMessageSize(65536).build();
            }
        } catch (Exception exception) {
            close();
            throw new IllegalStateException("Invalid dependency TLS configuration", exception);
        }
    }

    @Override
    public PaymentActor authenticate(String token, String workload) {
        if (token == null || token.isBlank() || token.length() > 8192 || token.chars().anyMatch(Character::isWhitespace))
            throw new PaymentProblem(401, "INVALID_ACCESS_TOKEN");
        if (auth == null) throw unavailable();
        try {
            var response = calls.call(() -> AccessContextServiceGrpc.newBlockingStub(auth)
                    .withDeadlineAfter(1500, TimeUnit.MILLISECONDS).resolveAccessContext(
                            ResolveAccessContextRequest.newBuilder().setAccessToken(token)
                                    .setExpectedAudience("obs-corporate-api").build()));
            return new PaymentActor(identifier(response.getUserId()), identifier(response.getProfileId()),
                    identifier(response.getLegalEntityId()), token, workload, identifier(response.getSessionId()));
        } catch (StatusRuntimeException exception) {
            if (exception.getStatus().getCode() == Status.Code.UNAUTHENTICATED)
                throw new PaymentProblem(401, "INVALID_ACCESS_TOKEN");
            throw unavailable();
        } catch (IllegalArgumentException exception) {
            throw new PaymentProblem(503, "INVALID_ACCESS_CONTEXT");
        }
    }

    @Override
    public java.util.List<PaymentCompany> companies(PaymentActor actor) {
        if (actor == null) throw new PaymentProblem(401, "AUTHENTICATION_REQUIRED");
        if (access == null) throw unavailable();
        var result = new java.util.ArrayList<PaymentCompany>(); var token = "";
        try {
            do {
                // Partial numbers would look complete, so too many companies are an error.
                if (result.size() >= 200) throw new PaymentProblem(400, "TOO_MANY_COMPANIES");
                String next = token;
                var page = calls.call(() -> CorporateProfileAccessServiceGrpc.newBlockingStub(access).withDeadlineAfter(1500, TimeUnit.MILLISECONDS)
                        .listAccessibleProfiles(ListAccessibleProfilesRequest.newBuilder().setUserId(actor.userId().toString()).setPageSize(50).setPageToken(next).build()));
                for (var profile : page.getProfilesList()) result.add(new PaymentCompany(new PaymentActor(actor.userId(), identifier(profile.getProfileId()),
                        identifier(profile.getLegalEntityId()), actor.token(), actor.workload(), actor.sessionId()), profile.getLegalEntityDisplayName()));
                token = page.getNextPageToken();
            } while (!token.isEmpty());
            return result;
        } catch (StatusRuntimeException exception) { throw unavailable(); }
        catch (IllegalArgumentException exception) { throw new PaymentProblem(503, "INVALID_ACCESS_DECISION"); }
    }

    @Override
    public void require(PaymentActor actor, String feature, String action, String resourceId) {
        if (actor == null) throw new PaymentProblem(401, "AUTHENTICATION_REQUIRED");
        if (access == null) throw unavailable();
        try {
            var membership = calls.call(() -> CorporateProfileAccessServiceGrpc.newBlockingStub(access)
                    .withDeadlineAfter(1500, TimeUnit.MILLISECONDS).resolveProfileAccess(
                            ResolveProfileAccessRequest.newBuilder().setUserId(actor.userId().toString())
                                    .setProfileId(actor.profileId().toString()).build()));
            if (!membership.getAllowed() || !actor.userId().toString().equals(membership.getUserId())
                    || !actor.profileId().toString().equals(membership.getProfileId())
                    || !actor.clientId().toString().equals(membership.getLegalEntityId()))
                throw new PaymentProblem(403, "ACCESS_DENIED");
            var permission = calls.call(() -> CorporateProfileAccessServiceGrpc.newBlockingStub(access)
                    .withDeadlineAfter(1500, TimeUnit.MILLISECONDS).checkProfilePermission(
                            CheckProfilePermissionRequest.newBuilder().setUserId(actor.userId().toString())
                                    .setProfileId(actor.profileId().toString()).setLegalEntityId(actor.clientId().toString())
                                    .setFeatureCode(feature).setAction(action).setResourceType("PAYMENT")
                                    .setResourceId(resourceId).build()));
            if (!permission.getAllowed()) throw new PaymentProblem(403, "ACCESS_DENIED");
        } catch (StatusRuntimeException exception) { throw unavailable(); }
    }

    @Override
    public AccountCheck checkAccounts(PaymentActor actor, PaymentData data) {
        if (actor == null) throw new PaymentProblem(401, "AUTHENTICATION_REQUIRED");
        if (account == null) throw new PaymentProblem(503, "ACCOUNT_SERVICE_UNAVAILABLE");
        try {
            var result = calls.call(() -> AccountServiceGrpc.newBlockingStub(account)
                    .withDeadlineAfter(1500, TimeUnit.MILLISECONDS).checkPaymentForUser(
                            CheckPaymentForUserRequest.newBuilder().setCorporateContextToken(actor.token())
                                    .setAccountId(data.sourceAccountId().toString()).setAmountMinor(data.amountMinor())
                                    .setCurrencyCode(alphaCurrency(data.currency())).build()));
            if (result.getAllowed() && (result.getAccountRevision() < 1 || result.getPolicyRevision() < 0))
                throw new PaymentProblem(503, "INVALID_ACCOUNT_RESPONSE");
            if (!result.getAllowed()) return new AccountCheck(false, "SOURCE_ACCOUNT_DENIED", result.getAccountRevision(), result.getPolicyRevision());
            if (data.type() == PaymentType.INTERNAL) {
                if (!usableDestination(actor, data, alphaCurrency(data.currency())))
                    return new AccountCheck(false, "DESTINATION_ACCOUNT_DENIED", result.getAccountRevision(), result.getPolicyRevision());
            }
            if (data.type() == PaymentType.SWIFT && data.swift() != null && data.swift().feeAccountId() != null) {
                // Fee accounts must be readable, belong to this client, and usable for payment creation.
                var fee = readAccountWire(actor, data.swift().feeAccountId());
                if (!actor.clientId().toString().equals(fee.getData().getClientId())
                        || fee.getData().getStatus() != AccountStatus.ACCOUNT_STATUS_ACTIVE
                        || !"UAH".equals(fee.getData().getCurrencyCode()))
                    return new AccountCheck(false, "FEE_ACCOUNT_DENIED", result.getAccountRevision(), result.getPolicyRevision());
                var feeAccess = calls.call(() -> AccountServiceGrpc.newBlockingStub(account)
                        .withDeadlineAfter(1500, TimeUnit.MILLISECONDS).checkAccessForUser(
                                CheckAccessForUserRequest.newBuilder().setCorporateContextToken(actor.token())
                                        .setAccountId(data.swift().feeAccountId().toString())
                                        .setFeatureCode("PAYMENTS_CREATE").setAction("CREATE").build()));
                if (!feeAccess.getAllowed()) return new AccountCheck(false, "FEE_ACCOUNT_DENIED", result.getAccountRevision(), result.getPolicyRevision());
            }
            return new AccountCheck(true, "ALLOWED", result.getAccountRevision(), result.getPolicyRevision());
        } catch (StatusRuntimeException exception) {
            return switch (exception.getStatus().getCode()) {
                case UNAUTHENTICATED -> throw new PaymentProblem(401, "INVALID_ACCESS_TOKEN");
                case PERMISSION_DENIED, NOT_FOUND -> new AccountCheck(false, "ACCOUNT_DENIED", 0, 0);
                default -> throw new PaymentProblem(503, "ACCOUNT_SERVICE_UNAVAILABLE");
            };
        }
    }

    @Override
    public PaymentAccount readAccount(PaymentActor actor, UUID id) {
        if (actor == null) throw new PaymentProblem(401, "AUTHENTICATION_REQUIRED");
        if (id == null) throw new PaymentProblem(400, "INVALID_ACCOUNT_ID");
        if (account == null) throw new PaymentProblem(503, "ACCOUNT_SERVICE_UNAVAILABLE");
        try {
            var response = readAccountWire(actor, id);
            var data = response.getData();
            if (!actor.clientId().toString().equals(data.getClientId()))
                throw new PaymentProblem(403, "ACCOUNT_DENIED");
            validateAccountCurrency(data);
            return new PaymentAccount(id, data.getAccountNumber(), data.getCompanyName(), data.getCurrencyCode(),
                    data.hasBalance() ? data.getBalance() : null);
        } catch (StatusRuntimeException exception) {
            throw switch (exception.getStatus().getCode()) {
                case UNAUTHENTICATED -> new PaymentProblem(401, "INVALID_ACCESS_TOKEN");
                case PERMISSION_DENIED, NOT_FOUND -> new PaymentProblem(403, "ACCOUNT_DENIED");
                default -> new PaymentProblem(503, "ACCOUNT_SERVICE_UNAVAILABLE");
            };
        }
    }

    @Override
    public java.util.List<PaymentAccount> accounts(PaymentActor actor) {
        if (actor == null) throw new PaymentProblem(401, "AUTHENTICATION_REQUIRED");
        if (account == null) throw new PaymentProblem(503, "ACCOUNT_SERVICE_UNAVAILABLE");
        var result = new java.util.ArrayList<PaymentAccount>(); String token = "";
        try {
            for (int page = 0; page < 20; page++) {
                var request = ListAccountsForUserRequest.newBuilder().setCorporateContextToken(actor.token()).setPageSize(100).setPageToken(token).build();
                var response = calls.call(() -> AccountServiceGrpc.newBlockingStub(account).withDeadlineAfter(3000, TimeUnit.MILLISECONDS).listAccountsForUser(request));
                for (var value : response.getAccountsList()) {
                    if (!value.hasData() || !actor.clientId().toString().equals(value.getData().getClientId())) throw new PaymentProblem(503, "INVALID_ACCOUNT_RESPONSE");
                    var data = value.getData(); validateAccountCurrency(data);
                    result.add(new PaymentAccount(UUID.fromString(value.getId()), data.getAccountNumber(), data.getCompanyName(), data.getCurrencyCode(), data.hasBalance() ? data.getBalance() : null));
                }
                token = response.getNextPageToken();
                if (token.isEmpty()) return result;
            }
            throw new PaymentProblem(409, "TOO_MANY_ACCOUNTS");
        } catch (StatusRuntimeException exception) {
            throw switch (exception.getStatus().getCode()) {
                case UNAUTHENTICATED -> new PaymentProblem(401, "INVALID_ACCESS_TOKEN");
                case PERMISSION_DENIED -> new PaymentProblem(403, "ACCOUNT_DENIED");
                default -> new PaymentProblem(503, "ACCOUNT_SERVICE_UNAVAILABLE");
            };
        }
    }

    @Override
    public void requireOperationAccount(UUID clientId, UUID accountId, String currency) {
        if (clientId == null || accountId == null || currency == null || !currency.matches("[A-Z]{3}"))
            throw new PaymentProblem(400, "INVALID_OPERATION_ACCOUNT");
        try {
            java.util.Currency.getInstance(currency);
        } catch (IllegalArgumentException exception) {
            throw new PaymentProblem(400, "INVALID_OPERATION_ACCOUNT");
        }
        if (account == null) throw new PaymentProblem(503, "ACCOUNT_SERVICE_UNAVAILABLE");
        try {
            Account response = calls.call(() -> AccountServiceGrpc.newBlockingStub(accountReader != null ? accountReader : account)
                    .withDeadlineAfter(1500, TimeUnit.MILLISECONDS).readAccount(ReadAccountRequest.newBuilder()
                            .setClientId(clientId.toString()).setAccountId(accountId.toString()).build()));
            if (!response.hasData() || !accountId.toString().equals(response.getId()) || response.getRevision() < 1)
                throw new PaymentProblem(503, "INVALID_ACCOUNT_RESPONSE");
            var data = response.getData();
            validateAccountCurrency(data);
            // Posted movements may arrive during history backfill after blocking or closure.
            if (data.getStatus() == AccountStatus.ACCOUNT_STATUS_UNSPECIFIED || data.getStatus() == AccountStatus.UNRECOGNIZED)
                throw new PaymentProblem(503, "INVALID_ACCOUNT_RESPONSE");
            if (!clientId.toString().equals(data.getClientId())
                    || !currency.equals(data.getCurrencyCode()))
                throw new PaymentProblem(403, "OPERATION_ACCOUNT_DENIED");
        } catch (StatusRuntimeException exception) {
            if (exception.getStatus().getCode() == Status.Code.NOT_FOUND
                    || exception.getStatus().getCode() == Status.Code.PERMISSION_DENIED)
                throw new PaymentProblem(403, "OPERATION_ACCOUNT_DENIED");
            throw new PaymentProblem(503, "ACCOUNT_SERVICE_UNAVAILABLE");
        }
    }

    @Override
    public void requirePayrollSource(UUID clientId, UUID accountId) {
        if (clientId == null || accountId == null) throw new PaymentProblem(400, "INVALID_PAYROLL_SOURCE");
        requireActive(clientId, accountId, "UAH", "PAYROLL_SOURCE_ACCOUNT_DENIED");
    }
    @Override
    public void requireActiveAccount(UUID clientId, UUID accountId, String currency) { requireActive(clientId, accountId, alphaCurrency(currency), "ACCOUNT_DENIED"); }

    private void requireActive(UUID clientId, UUID accountId, String currency, String denial) {
        if (account == null) throw new PaymentProblem(503, "ACCOUNT_SERVICE_UNAVAILABLE");
        try {
            Account response = calls.call(() -> AccountServiceGrpc.newBlockingStub(accountReader != null ? accountReader : account)
                    .withDeadlineAfter(1500, TimeUnit.MILLISECONDS).readAccount(ReadAccountRequest.newBuilder()
                            .setClientId(clientId.toString()).setAccountId(accountId.toString()).build()));
            if (!response.hasData() || !accountId.toString().equals(response.getId()) || response.getRevision() < 1)
                throw new PaymentProblem(503, "INVALID_ACCOUNT_RESPONSE");
            if (!clientId.toString().equals(response.getData().getClientId())
                    || response.getData().getStatus() != AccountStatus.ACCOUNT_STATUS_ACTIVE
                    || !currency.equals(response.getData().getCurrencyCode()))
                throw new PaymentProblem(403, denial);
        } catch (StatusRuntimeException exception) {
            if (exception.getStatus().getCode() == Status.Code.NOT_FOUND || exception.getStatus().getCode() == Status.Code.PERMISSION_DENIED)
                throw new PaymentProblem(403, denial);
            throw new PaymentProblem(503, "ACCOUNT_SERVICE_UNAVAILABLE");
        }
    }

    private boolean usableDestination(PaymentActor actor, PaymentData payment, String currency) {
        var destination = readAccountWire(actor, payment.destinationAccountId());
        var data = destination.getData();
        if (!actor.clientId().toString().equals(data.getClientId())
                || data.getStatus() != AccountStatus.ACCOUNT_STATUS_ACTIVE
                || !currency.equals(data.getCurrencyCode())) return false;
        if (payment.domestic() != null && payment.domestic().category() == PaymentCategory.OWN_ACCOUNTS) {
            var beneficiary = payment.beneficiary();
            return beneficiary != null && UkrainianIban.isValid(beneficiary.account())
                    && UkrainianIban.isValid(data.getAccountNumber())
                    && data.getAccountNumber().equals(beneficiary.account());
        }
        return true;
    }

    private Account readAccountWire(PaymentActor actor, UUID id) {
        var response = calls.call(() -> AccountServiceGrpc.newBlockingStub(account)
                .withDeadlineAfter(1500, TimeUnit.MILLISECONDS).readAccountForUser(
                        ReadAccountForUserRequest.newBuilder().setCorporateContextToken(actor.token())
                                .setAccountId(id.toString()).build()));
        if (!response.hasData() || !id.toString().equals(response.getId()) || response.getRevision() < 1)
            throw new PaymentProblem(503, "INVALID_ACCOUNT_RESPONSE");
        return response;
    }

    private static void validateAccountCurrency(AccountDetails data) {
        try {
            if (!data.getCurrencyCode().matches("[A-Z]{3}")) throw new IllegalArgumentException();
            var currency = java.util.Currency.getInstance(data.getCurrencyCode());
            if (data.hasCurrencyNumericCode() && data.getCurrencyNumericCode() != currency.getNumericCode())
                throw new IllegalArgumentException();
        } catch (IllegalArgumentException exception) {
            throw new PaymentProblem(503, "INVALID_ACCOUNT_RESPONSE");
        }
    }

    private static String alphaCurrency(String currency) {
        if (currency.matches("[0-9]{3}")) return java.util.Currency.getAvailableCurrencies().stream()
                .filter(c -> c.getNumericCodeAsString().equals(currency)).findFirst().orElseThrow(() -> new PaymentProblem(400, "INVALID_CURRENCY")).getCurrencyCode();
        return currency;
    }
    private static UUID identifier(String value) {
        UUID id = UUID.fromString(value);
        if (id.version() != 7 || id.variant() != 2 || !id.toString().equals(value))
            throw new IllegalArgumentException("Auth identifiers must be UUID v7");
        return id;
    }
    private static boolean present(String value) { return value != null && !value.isBlank(); }
    private static PaymentProblem unavailable() { return new PaymentProblem(503, "ACCESS_SERVICE_UNAVAILABLE"); }
    @PreDestroy
    public void close() {
        if (auth != null) auth.shutdownNow();
        if (access != null) access.shutdownNow();
        if (account != null) account.shutdownNow();
        if (accountReader != null) accountReader.shutdownNow();
    }
}
