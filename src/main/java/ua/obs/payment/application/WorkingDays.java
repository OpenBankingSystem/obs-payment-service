package ua.obs.payment.application;

import java.time.*;
import org.springframework.stereotype.Component;
import ua.obs.payment.domain.StandingOrderSchedule;
import ua.obs.payment.integration.reference.PaymentReferenceData;

/** Weekends are always known; holidays come from the bank's directory when it is loaded. */
@Component
public class WorkingDays {
    static final ZoneId BANK_ZONE = ZoneId.of("Europe/Kyiv");
    private final PaymentReferenceData reference;
    private final Clock clock;
    public WorkingDays(PaymentReferenceData reference, Clock clock) { this.reference = reference; this.clock = clock; }
    LocalDate today() { return LocalDate.now(clock.withZone(BANK_ZONE)); }
    boolean working(LocalDate day) {
        return day.getDayOfWeek() != DayOfWeek.SATURDAY && day.getDayOfWeek() != DayOfWeek.SUNDAY
                && reference.nonWorkingDay(day) != PaymentReferenceData.LookupStatus.FOUND;
    }
    LocalDate shift(LocalDate day, StandingOrderSchedule.NonWorkingDay rule) {
        if (rule == StandingOrderSchedule.NonWorkingDay.SAME) return day;
        var result = day;
        for (int i = 0; i < 14 && !working(result); i++) result = rule == StandingOrderSchedule.NonWorkingDay.NEXT ? result.plusDays(1) : result.minusDays(1);
        return result;
    }
}
