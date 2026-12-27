package ua.obs.payment.domain;

import java.time.LocalDate;
import java.time.temporal.ChronoUnit;

/** Both dates are included. The first payment is due on startDate, later ones every interval weeks or months. */
public record StandingOrderSchedule(Cadence cadence, Integer interval, LocalDate startDate, LocalDate endDate, NonWorkingDay nonWorkingDay) {
    public enum Cadence { WEEKLY, MONTHLY }
    /** What to do when a payment falls on a weekend or holiday. */
    public enum NonWorkingDay { NEXT, PREVIOUS, SAME }

    /** Counted from the start, so a payment on the 31st returns to the 31st after a short month. */
    public LocalDate date(int number) {
        long steps = (long) (number - 1) * interval;
        return cadence == Cadence.WEEKLY ? startDate.plusWeeks(steps) : startDate.plusMonths(steps);
    }
    public int count() {
        long units = cadence == Cadence.WEEKLY ? ChronoUnit.WEEKS.between(startDate, endDate) : ChronoUnit.MONTHS.between(startDate, endDate.plusDays(1));
        int number = (int) (units / interval) + 1;
        while (number > 1 && date(number).isAfter(endDate)) number--;
        while (!date(number + 1).isAfter(endDate)) number++;
        return number;
    }
    /** First payment due on or after the day; larger than count() when none is left. */
    public int firstFrom(LocalDate day) {
        int number = 1, last = count();
        while (number <= last && date(number).isBefore(day)) number++;
        return number;
    }
}
