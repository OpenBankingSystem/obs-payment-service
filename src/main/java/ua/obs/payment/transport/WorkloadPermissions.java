package ua.obs.payment.transport;

import java.net.URI;
import java.util.Collections;
import java.util.Set;
import org.springframework.boot.context.properties.ConfigurationProperties;

@ConfigurationProperties("payment.workloads")
public record WorkloadPermissions(Set<String> delegatedCallers, Set<String> authorizers, Set<String> bankUpdaters,
                                  Set<String> backofficeReaders, Set<String> payrollCreators, Set<String> budgetReaders) {
    @org.springframework.boot.context.properties.bind.ConstructorBinding
    public WorkloadPermissions {
        delegatedCallers = copy(delegatedCallers);
        authorizers = copy(authorizers);
        bankUpdaters = copy(bankUpdaters);
        backofficeReaders = copy(backofficeReaders);
        payrollCreators = copy(payrollCreators);
        budgetReaders = copy(budgetReaders);
        if (!Collections.disjoint(delegatedCallers, authorizers) || !Collections.disjoint(delegatedCallers, bankUpdaters)
                || !Collections.disjoint(authorizers, bankUpdaters)
                || !Collections.disjoint(backofficeReaders, delegatedCallers)
                || !Collections.disjoint(backofficeReaders, authorizers)
                || !Collections.disjoint(backofficeReaders, bankUpdaters)
                || !Collections.disjoint(payrollCreators, delegatedCallers)
                || !Collections.disjoint(payrollCreators, authorizers)
                || !Collections.disjoint(payrollCreators, bankUpdaters)
                || !Collections.disjoint(payrollCreators, backofficeReaders)
                || !Collections.disjoint(budgetReaders, delegatedCallers) || !Collections.disjoint(budgetReaders, authorizers)
                || !Collections.disjoint(budgetReaders, bankUpdaters) || !Collections.disjoint(budgetReaders, backofficeReaders)
                || !Collections.disjoint(budgetReaders, payrollCreators)) {
            throw new IllegalArgumentException("Delegated, authorization, bank-update, employee-read, payroll and budget workloads must be distinct");
        }
    }

    public WorkloadPermissions(Set<String> delegatedCallers, Set<String> authorizers, Set<String> bankUpdaters, Set<String> backofficeReaders) {
        this(delegatedCallers, authorizers, bankUpdaters, backofficeReaders, Set.of(), Set.of());
    }

    public WorkloadPermissions(Set<String> delegatedCallers, Set<String> authorizers, Set<String> bankUpdaters) {
        this(delegatedCallers, authorizers, bankUpdaters, Set.of(), Set.of(), Set.of());
    }

    public WorkloadPermissions(Set<String> delegatedCallers, Set<String> authorizers, Set<String> bankUpdaters, Set<String> backofficeReaders, Set<String> payrollCreators) {
        this(delegatedCallers, authorizers, bankUpdaters, backofficeReaders, payrollCreators, Set.of());
    }

    static boolean validIdentity(String value) {
        try {
            var uri = URI.create(value);
            return value.length() <= 200 && "spiffe".equals(uri.getScheme()) && uri.getHost() != null
                    && uri.getUserInfo() == null && uri.getPort() == -1 && uri.getQuery() == null && uri.getFragment() == null
                    && uri.getPath() != null && !uri.getPath().isBlank();
        } catch (IllegalArgumentException | NullPointerException exception) { return false; }
    }

    private static Set<String> copy(Set<String> values) {
        if (values == null) return Set.of();
        if (values.stream().anyMatch(value -> !validIdentity(value))) {
            throw new IllegalArgumentException("Workload allowlists must contain valid SPIFFE URI identities");
        }
        return Set.copyOf(values);
    }
}
