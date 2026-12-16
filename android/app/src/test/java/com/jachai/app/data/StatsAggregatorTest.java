package com.jachai.app.data;

import static org.junit.Assert.assertArrayEquals;
import static org.junit.Assert.assertEquals;

import org.junit.Test;

import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneId;
import java.time.ZonedDateTime;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;

public class StatsAggregatorTest {
    private static final ZoneId DHAKA = ZoneId.of("Asia/Dhaka");
    private static final ZoneId LONDON = ZoneId.of("Europe/London");

    private static long at(ZoneId zone, int y, int m, int d, int h) {
        return ZonedDateTime.of(y, m, d, h, 0, 0, 0, zone).toInstant().toEpochMilli();
    }

    private static Instant now(ZoneId zone, int y, int m, int d, int h) {
        return Instant.ofEpochMilli(at(zone, y, m, d, h));
    }

    private static StatsAggregator.Item item(ZoneId zone, int y, int m, int d, int h, String verdict, String kind) {
        return new StatsAggregator.Item(at(zone, y, m, d, h), zone.getId(), verdict, kind);
    }

    @Test
    public void weekHasSevenDailyBucketsEndingToday() {
        List<StatsAggregator.Item> items = Arrays.asList(
                item(DHAKA, 2026, 12, 15, 10, CheckEntity.RED, CheckEntity.TEXT),
                item(DHAKA, 2026, 12, 15, 11, CheckEntity.GREEN, CheckEntity.PHOTO),
                item(DHAKA, 2026, 12, 9, 9, CheckEntity.UNSURE, CheckEntity.VIDEO),
                item(DHAKA, 2026, 12, 8, 23, CheckEntity.RED, CheckEntity.TEXT));  // 8 days ago: outside
        StatsAggregator.Summary s = StatsAggregator.summarize(items, StatsAggregator.Range.WEEK, DHAKA,
                now(DHAKA, 2026, 12, 15, 20), 0, 0);
        assertEquals(3, s.total);
        assertEquals(1, s.fakes);
        assertEquals(1, s.real);
        assertEquals(1, s.unsure);
        assertEquals(1, s.text);
        assertEquals(1, s.photo);
        assertEquals(1, s.video);
        assertArrayEquals(new int[]{1, 0, 0, 0, 0, 0, 2}, s.buckets);
        assertEquals(LocalDate.of(2026, 12, 9), s.bucketStarts[0]);
        assertEquals(LocalDate.of(2026, 12, 15), s.bucketStarts[6]);
    }

    @Test
    public void checkStaysOnTheDayItWasMadeAfterTravelling() {
        // 01:00 on Monday in Dhaka is still Sunday evening in London. After flying to London it stays on Monday.
        List<StatsAggregator.Item> items = new ArrayList<>();
        items.add(item(DHAKA, 2026, 12, 14, 1, CheckEntity.RED, CheckEntity.TEXT));
        StatsAggregator.Summary s = StatsAggregator.summarize(items, StatsAggregator.Range.WEEK, LONDON,
                now(LONDON, 2026, 12, 15, 12), 0, 0);
        int monday = Arrays.asList(s.bucketStarts).indexOf(LocalDate.of(2026, 12, 14));
        assertEquals(1, s.buckets[monday]);
        assertEquals(0, s.buckets[monday - 1]);
    }

    @Test
    public void unknownZoneFallsBackToCurrentZone() {
        List<StatsAggregator.Item> items = new ArrayList<>();
        items.add(new StatsAggregator.Item(at(DHAKA, 2026, 12, 15, 12), "Mars/Olympus", CheckEntity.GREEN, CheckEntity.TEXT));
        items.add(new StatsAggregator.Item(at(DHAKA, 2026, 12, 15, 12), null, CheckEntity.GREEN, CheckEntity.TEXT));
        StatsAggregator.Summary s = StatsAggregator.summarize(items, StatsAggregator.Range.WEEK, DHAKA,
                now(DHAKA, 2026, 12, 15, 20), 0, 0);
        assertEquals(2, s.buckets[6]);
    }

    @Test
    public void monthBucketsFollowCalendarWeeksOfTheMonth() {
        List<StatsAggregator.Item> items = Arrays.asList(
                item(DHAKA, 2026, 12, 1, 0, CheckEntity.RED, CheckEntity.TEXT),
                item(DHAKA, 2026, 12, 7, 23, CheckEntity.RED, CheckEntity.TEXT),
                item(DHAKA, 2026, 12, 8, 0, CheckEntity.GREEN, CheckEntity.TEXT),
                item(DHAKA, 2026, 12, 31, 23, CheckEntity.GREEN, CheckEntity.TEXT),
                item(DHAKA, 2026, 11, 30, 23, CheckEntity.GREEN, CheckEntity.TEXT)); // last month
        StatsAggregator.Summary s = StatsAggregator.summarize(items, StatsAggregator.Range.MONTH, DHAKA,
                now(DHAKA, 2026, 12, 15, 12), 0, 0);
        assertEquals(4, s.total);
        assertArrayEquals(new int[]{2, 1, 0, 0, 1}, s.buckets);
        assertEquals(LocalDate.of(2026, 12, 29), s.bucketStarts[4]);
        assertEquals(LocalDate.of(2026, 12, 31), s.bucketEnds[4]);
    }

    @Test
    public void februaryOfACommonYearHasFourWeeks() {
        StatsAggregator.Summary s = StatsAggregator.summarize(new ArrayList<>(), StatsAggregator.Range.MONTH, DHAKA,
                now(DHAKA, 2027, 2, 10, 12), 0, 0);
        assertEquals(4, s.buckets.length);
        StatsAggregator.Summary leap = StatsAggregator.summarize(new ArrayList<>(), StatsAggregator.Range.MONTH, DHAKA,
                now(DHAKA, 2028, 2, 10, 12), 0, 0);
        assertEquals(5, leap.buckets.length);
    }

    @Test
    public void allTimeHasTwelveMonthsAndAddsTheOldAppsCounts() {
        List<StatsAggregator.Item> items = Arrays.asList(
                item(DHAKA, 2026, 12, 3, 12, CheckEntity.RED, CheckEntity.TEXT),
                item(DHAKA, 2026, 1, 3, 12, CheckEntity.GREEN, CheckEntity.TEXT),
                item(DHAKA, 2025, 6, 3, 12, CheckEntity.GREEN, CheckEntity.TEXT)); // older than the chart
        StatsAggregator.Summary s = StatsAggregator.summarize(items, StatsAggregator.Range.ALL, DHAKA,
                now(DHAKA, 2026, 12, 15, 12), 10, 4);
        assertEquals(13, s.total);   // 3 stored + 10 from before history was kept
        assertEquals(5, s.fakes);
        assertEquals(8, s.real);
        assertEquals(12, s.buckets.length);
        assertEquals(LocalDate.of(2026, 1, 1), s.bucketStarts[0]);
        assertEquals(1, s.buckets[0]);
        assertEquals(1, s.buckets[11]);
    }
}
