package com.unifiedmedia.cms.product;
import org.junit.jupiter.api.Test;
import java.time.*;
import static org.assertj.core.api.Assertions.*;
class OrganizerCronScheduleTest {
    @Test void previewAndSchedulerUseSameNextOccurrenceAndDoNotReplayMissedTimes(){
        var now=Instant.parse("2026-10-17T00:02:01Z");
        var preview=OrganizerCronSchedule.preview("0 */5 * * * *","Asia/Shanghai",now);
        assertThat(preview.nextRuns()).hasSize(5).startsWith(Instant.parse("2026-10-17T00:05:00Z"));
        assertThat(OrganizerDirectoryWatchService.nextSchedule(OrganizerDirectoryWatchService.Mode.CRON,5,"02:00","Asia/Shanghai","0 */5 * * * *",now)).isEqualTo(preview.nextRuns().get(0));
        assertThat(OrganizerCronSchedule.next("0 */5 * * * *","Asia/Shanghai",preview.nextRuns().get(0))).isEqualTo(preview.nextRuns().get(1));
    }
    @Test void weekdaysWeeklyMonthlyAndLeapDayAreActualCalendarPlans(){
        var saturday=Instant.parse("2026-10-17T00:00:00Z");
        assertThat(OrganizerCronSchedule.next("0 0 9 * * MON-FRI","Asia/Shanghai",saturday)).isEqualTo(Instant.parse("2026-10-19T01:00:00Z"));
        assertThat(OrganizerCronSchedule.next("0 0 2 * * MON","Asia/Shanghai",saturday)).isEqualTo(Instant.parse("2026-10-18T18:00:00Z"));
        assertThat(OrganizerCronSchedule.next("0 0 2 1 * *","Asia/Shanghai",saturday)).isEqualTo(Instant.parse("2026-10-31T18:00:00Z"));
        assertThat(OrganizerCronSchedule.next("0 0 0 29 2 *","UTC",saturday)).isEqualTo(Instant.parse("2028-02-29T00:00:00Z"));
    }
    @Test void invalidFieldCountsRangesZonesAndImpossibleDatesAreRejected(){
        var now=Instant.parse("2026-10-17T00:00:00Z");
        for(var value:new String[]{"", "* * * * *", "0 0 2 * * ? *", "0 70 * * * *", "x * * * * *"})
            assertThatThrownBy(()->OrganizerCronSchedule.preview(value,"UTC",now)).isInstanceOf(IllegalArgumentException.class).hasMessageContaining("6段");
        assertThatThrownBy(()->OrganizerCronSchedule.preview("0 0 0 30 2 *","UTC",now)).hasMessageContaining("没有可执行");
        assertThatThrownBy(()->OrganizerCronSchedule.preview("0 0 * * * *","Not/AZone",now)).hasMessageContaining("时区无效");
    }
    @Test void springCronHandlesDstUsingTheSelectedZone(){
        assertThat(OrganizerCronSchedule.next("0 30 2 * * *","America/New_York",Instant.parse("2026-03-08T05:00:00Z"))).isEqualTo(Instant.parse("2026-03-09T06:30:00Z"));
        var first=OrganizerCronSchedule.next("0 30 1 * * *","America/New_York",Instant.parse("2026-11-01T04:00:00Z"));
        assertThat(first).isEqualTo(Instant.parse("2026-11-01T05:30:00Z"));
        assertThat(OrganizerCronSchedule.next("0 30 1 * * *","America/New_York",first)).isEqualTo(Instant.parse("2026-11-01T06:30:00Z"));
    }
}
