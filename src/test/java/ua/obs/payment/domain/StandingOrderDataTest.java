package ua.obs.payment.domain;

import static org.assertj.core.api.Assertions.*;

import java.time.LocalDate;
import java.util.*;
import org.junit.jupiter.api.Test;
import ua.obs.payment.domain.StandingOrderSchedule.*;

public class StandingOrderDataTest {
    private static StandingOrderSchedule schedule(Cadence cadence, int interval, String start, String end) { return new StandingOrderSchedule(cadence, interval, LocalDate.parse(start), LocalDate.parse(end), NonWorkingDay.NEXT); }
    public static PaymentData template(LocalDate date, String number) {
        return new PaymentData(PaymentType.DOMESTIC, UUID.fromString("01991df1-1000-7000-8000-000000000005"), null, number, date, date, 150_000L, "UAH", "Оренда за {period}",
                new Party("UA713223130000026000999010090", "ТОВ Орендодавець", "12345678", "322313", "Банк", "UA", null, "U", null, null), List.of(), null, null, null, null);
    }
    @Test void monthEndReturnsAndEveryDateStaysWithinTheOrder() {
        var monthly = schedule(Cadence.MONTHLY, 1, "2027-01-31", "2027-05-30");
        assertThat(java.util.stream.IntStream.rangeClosed(1, monthly.count()).mapToObj(n -> monthly.date(n).toString())).containsExactly("2027-01-31", "2027-02-28", "2027-03-31", "2027-04-30");
        assertThat(schedule(Cadence.MONTHLY, 3, "2027-01-15", "2027-12-31").count()).isEqualTo(4);
        assertThat(schedule(Cadence.WEEKLY, 2, "2027-01-01", "2027-01-29").count()).isEqualTo(3);
        assertThat(schedule(Cadence.MONTHLY, 1, "2027-01-15", "2027-01-15").count()).isEqualTo(1);
        for (int day = 1; day <= 31; day++) for (int length = 0; length < 400; length += 7) {
            var any = new StandingOrderSchedule(Cadence.MONTHLY, 1, LocalDate.of(2027, 1, day), LocalDate.of(2027, 1, day).plusDays(length), NonWorkingDay.SAME);
            assertThat(any.date(any.count())).isBeforeOrEqualTo(any.endDate()); assertThat(any.date(any.count() + 1)).isAfter(any.endDate());
        }
        assertThat(monthly.firstFrom(LocalDate.parse("2027-02-28"))).isEqualTo(2); assertThat(monthly.firstFrom(LocalDate.parse("2027-06-01"))).isEqualTo(5);
    }
    @Test void onlyDatesNumberAndPeriodVary() {
        var data = new StandingOrderData(template(null, "RENT"), schedule(Cadence.MONTHLY, 1, "2027-01-31", "2027-12-31"));
        assertThat(data.validate()).isEmpty();
        var payment = data.payment(2, LocalDate.parse("2027-03-01"));
        assertThat(payment.documentNumber()).isEqualTo("RENT-2"); assertThat(payment.purpose()).isEqualTo("Оренда за 02.2027"); assertThat(payment.documentDate()).isEqualTo("2027-03-01");
        assertThat(payment.beneficiary()).isEqualTo(data.payment().beneficiary()); assertThat(payment.amountMinor()).isEqualTo(150_000);
    }
    @Test void incompleteOrdersAreExplained() {
        assertThat(new StandingOrderData(template(LocalDate.parse("2027-01-01"), "RENT"), schedule(Cadence.MONTHLY, 1, "2027-01-31", "2033-01-31")).validate())
                .contains(new ValidationIssue("payment.documentDate", "SET_BY_SCHEDULE"), new ValidationIssue("schedule.endDate", "LONGER_THAN_FIVE_YEARS"));
        assertThat(new StandingOrderData(template(null, "RENT"), new StandingOrderSchedule(null, 0, null, null, null)).validate()).extracting(ValidationIssue::field)
                .contains("schedule.cadence", "schedule.interval", "schedule.startDate", "schedule.endDate", "schedule.nonWorkingDay");
    }
}
