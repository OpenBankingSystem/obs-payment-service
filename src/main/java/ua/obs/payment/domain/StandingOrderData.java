package ua.obs.payment.domain;

import java.time.LocalDate;
import java.time.format.DateTimeFormatter;
import java.util.*;

/**
 * What the company signs once. The payment part is complete except for its dates; documentNumber is the common beginning of
 * the numbers. "{period}" in the purpose becomes the month of the scheduled date. Nothing else ever varies.
 */
public record StandingOrderData(PaymentData payment, StandingOrderSchedule schedule) {
    public static final String PERIOD = "{period}";
    private static final DateTimeFormatter MONTH = DateTimeFormatter.ofPattern("MM.uuuu");

    public List<ValidationIssue> validate() {
        var issues = new ArrayList<ValidationIssue>();
        if (payment == null) issues.add(new ValidationIssue("payment", "REQUIRED"));
        if (schedule == null) issues.add(new ValidationIssue("schedule", "REQUIRED"));
        if (!issues.isEmpty()) return issues;
        if (payment.type() != PaymentType.DOMESTIC && payment.type() != PaymentType.INTERNAL) issues.add(new ValidationIssue("payment.type", "DOMESTIC_OR_INTERNAL_REQUIRED"));
        if (payment.documentDate() != null) issues.add(new ValidationIssue("payment.documentDate", "SET_BY_SCHEDULE"));
        if (payment.valueDate() != null) issues.add(new ValidationIssue("payment.valueDate", "SET_BY_SCHEDULE"));
        if (payment.documentNumber() != null && payment.documentNumber().length() > 30) issues.add(new ValidationIssue("payment.documentNumber", "TOO_LONG"));
        if (schedule.cadence() == null) issues.add(new ValidationIssue("schedule.cadence", "REQUIRED"));
        if (schedule.nonWorkingDay() == null) issues.add(new ValidationIssue("schedule.nonWorkingDay", "REQUIRED"));
        if (schedule.interval() == null || schedule.interval() < 1 || schedule.interval() > 12) issues.add(new ValidationIssue("schedule.interval", "INVALID_INTERVAL"));
        if (schedule.startDate() == null) issues.add(new ValidationIssue("schedule.startDate", "REQUIRED"));
        if (schedule.endDate() == null) issues.add(new ValidationIssue("schedule.endDate", "REQUIRED"));
        else if (schedule.startDate() != null && schedule.endDate().isBefore(schedule.startDate())) issues.add(new ValidationIssue("schedule.endDate", "BEFORE_START_DATE"));
        else if (schedule.startDate() != null && schedule.endDate().isAfter(schedule.startDate().plusYears(5))) issues.add(new ValidationIssue("schedule.endDate", "LONGER_THAN_FIVE_YEARS"));
        if (issues.isEmpty()) for (var issue : PaymentRules.validate(payment(1, schedule.startDate()), true)) issues.add(new ValidationIssue("payment." + issue.field(), issue.code()));
        return issues;
    }
    /** The exact payment number n made on the given day. Also used to prove to the bank that a payment follows the signed order. */
    public PaymentData payment(int number, LocalDate day) {
        var p = payment;
        String purpose = p.purpose() == null ? null : p.purpose().replace(PERIOD, schedule.date(number).format(MONTH));
        return new PaymentData(p.type(), p.sourceAccountId(), p.destinationAccountId(), p.documentNumber() == null ? null : p.documentNumber() + "-" + number, day, day,
                p.amountMinor(), p.currency(), purpose, p.beneficiary(), p.taxes(), p.actualPayer(), p.actualBeneficiary(), p.swift(), p.regulatory(), p.domestic());
    }
}
