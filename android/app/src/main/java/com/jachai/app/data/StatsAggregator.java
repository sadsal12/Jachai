package com.jachai.app.data;

import java.time.Instant;
import java.time.LocalDate;
import java.time.YearMonth;
import java.time.ZoneId;
import java.util.List;

/**
 * Weekly / monthly / all-time numbers for Insights. Plain Java (no Android types) so it's unit-tested on the JVM.
 *
 * Each check is placed on the calendar day it had where it was made (its saved zone), so flying from Dhaka to
 * London doesn't move Monday's checks to Sunday. "Today" and "this month" use the phone's current zone.
 */
public final class StatsAggregator {
    public enum Range { WEEK, MONTH, ALL }

    /** The fields Insights needs from a stored check. */
    public static final class Item {
        final long createdAtMs;
        final String zoneId;
        final String verdict;
        final String kind;

        public Item(long createdAtMs, String zoneId, String verdict, String kind) {
            this.createdAtMs = createdAtMs;
            this.zoneId = zoneId;
            this.verdict = verdict;
            this.kind = kind;
        }

        public static Item of(CheckEntity c) {
            return new Item(c.createdAt, c.zoneId, c.verdict, c.kind);
        }

        LocalDate localDate(ZoneId fallback) {
            ZoneId zone;
            try {
                zone = zoneId != null ? ZoneId.of(zoneId) : fallback;
            } catch (RuntimeException e) {
                zone = fallback;  // an id this phone's tz database doesn't know
            }
            return Instant.ofEpochMilli(createdAtMs).atZone(zone).toLocalDate();
        }
    }

    /** Totals for a range plus chart buckets (oldest first). */
    public static final class Summary {
        public int total, fakes, real, unsure;
        public int text, photo, video;
        public int[] buckets = new int[0];
        /** First day of each bucket (a day for WEEK, the week's first day for MONTH, the month's 1st for ALL). */
        public LocalDate[] bucketStarts = new LocalDate[0];
        /** Last day of each bucket (same as start for days). */
        public LocalDate[] bucketEnds = new LocalDate[0];
    }

    private StatsAggregator() {}

    /**
     * @param baselineChecks checks counted by older app versions before history was kept (all-time only)
     * @param baselineFakes  fakes among those
     */
    public static Summary summarize(List<Item> items, Range range, ZoneId zone, Instant now,
                                    int baselineChecks, int baselineFakes) {
        LocalDate today = now.atZone(zone).toLocalDate();
        Summary s = new Summary();
        LocalDate from, to;
        switch (range) {
            case WEEK:
                from = today.minusDays(6);
                to = today;
                s.bucketStarts = new LocalDate[7];
                for (int i = 0; i < 7; i++) s.bucketStarts[i] = from.plusDays(i);
                s.bucketEnds = s.bucketStarts.clone();
                break;
            case MONTH: {
                YearMonth month = YearMonth.from(today);
                from = month.atDay(1);
                to = month.atEndOfMonth();
                // Days 1-7, 8-14, 15-21, 22-28, 29-end: 4 buckets in February of a common year, otherwise 5.
                int n = (month.lengthOfMonth() + 6) / 7;
                s.bucketStarts = new LocalDate[n];
                s.bucketEnds = new LocalDate[n];
                for (int i = 0; i < n; i++) {
                    s.bucketStarts[i] = from.plusDays(7L * i);
                    LocalDate end = s.bucketStarts[i].plusDays(6);
                    s.bucketEnds[i] = end.isAfter(to) ? to : end;
                }
                break;
            }
            default: {
                YearMonth first = YearMonth.from(today).minusMonths(11);
                from = LocalDate.MIN;
                to = LocalDate.MAX;
                s.bucketStarts = new LocalDate[12];
                s.bucketEnds = new LocalDate[12];
                for (int i = 0; i < 12; i++) {
                    s.bucketStarts[i] = first.plusMonths(i).atDay(1);
                    s.bucketEnds[i] = first.plusMonths(i).atEndOfMonth();
                }
            }
        }
        s.buckets = new int[s.bucketStarts.length];

        for (Item it : items) {
            LocalDate d = it.localDate(zone);
            if (d.isBefore(from) || d.isAfter(to)) continue;
            s.total++;
            if (CheckEntity.RED.equals(it.verdict)) s.fakes++;
            else if (CheckEntity.UNSURE.equals(it.verdict)) s.unsure++;
            else s.real++;
            if (CheckEntity.VIDEO.equals(it.kind)) s.video++;
            else if (CheckEntity.PHOTO.equals(it.kind)) s.photo++;
            else s.text++;
            int b = bucketOf(s, d);
            if (b >= 0) s.buckets[b]++;
        }

        if (range == Range.ALL && baselineChecks > 0) {
            int fakes = Math.min(baselineFakes, baselineChecks);
            s.total += baselineChecks;
            s.fakes += fakes;
            s.real += baselineChecks - fakes;
        }
        return s;
    }

    private static int bucketOf(Summary s, LocalDate d) {
        for (int i = 0; i < s.bucketStarts.length; i++) {
            if (!d.isBefore(s.bucketStarts[i]) && !d.isAfter(s.bucketEnds[i])) return i;
        }
        return -1;
    }
}
