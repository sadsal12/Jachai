package com.jachai.app.notify;

import static org.junit.Assert.assertEquals;

import org.junit.Test;

import java.time.ZoneId;
import java.time.ZonedDateTime;
import java.util.concurrent.TimeUnit;

public class RemindersTest {
    private static final ZoneId DHAKA = ZoneId.of("Asia/Dhaka");

    @Test
    public void sundayBeforeSevenIsTheSameDay() {
        // 13 Dec 2026 is a Sunday.
        ZonedDateTime now = ZonedDateTime.of(2026, 12, 13, 18, 0, 0, 0, DHAKA);
        assertEquals(TimeUnit.HOURS.toMillis(1), Reminders.millisUntilNextSummary(now));
    }

    @Test
    public void sundayAtOrAfterSevenIsNextWeek() {
        ZonedDateTime now = ZonedDateTime.of(2026, 12, 13, 19, 0, 0, 0, DHAKA);
        assertEquals(TimeUnit.DAYS.toMillis(7), Reminders.millisUntilNextSummary(now));
    }

    @Test
    public void midweekGoesToComingSunday() {
        ZonedDateTime now = ZonedDateTime.of(2026, 12, 15, 19, 0, 0, 0, DHAKA); // Tuesday
        assertEquals(TimeUnit.DAYS.toMillis(5), Reminders.millisUntilNextSummary(now));
    }

    @Test
    public void respectsDaylightSavingChanges() {
        // London clocks go back on Sunday 25 Oct 2026: 19:00 local is still the target.
        ZoneId london = ZoneId.of("Europe/London");
        ZonedDateTime now = ZonedDateTime.of(2026, 10, 24, 19, 0, 0, 0, london);
        assertEquals(TimeUnit.HOURS.toMillis(25), Reminders.millisUntilNextSummary(now));
    }
}
