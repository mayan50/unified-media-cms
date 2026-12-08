package com.unifiedmedia.cms.product;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import java.time.*;
import java.nio.file.*;
import java.util.*;
import static org.assertj.core.api.Assertions.*;
class AutomaticOrganizerScheduleTest {
    @TempDir Path root;
    @Test void dailyTimeUsesExplicitZoneAndSkipsMissedDays(){
        var mode=OrganizerDirectoryWatchService.Mode.DAILY;
        assertThat(OrganizerDirectoryWatchService.nextSchedule(mode,5,"02:00","Asia/Shanghai",Instant.parse("2026-10-17T17:00:00Z"))).isEqualTo(Instant.parse("2026-10-17T18:00:00Z"));
        assertThat(OrganizerDirectoryWatchService.nextSchedule(mode,5,"02:00","Asia/Shanghai",Instant.parse("2026-10-17T18:00:00Z"))).isEqualTo(Instant.parse("2026-10-18T18:00:00Z"));
        assertThat(OrganizerDirectoryWatchService.nextSchedule(mode,5,"02:30","America/New_York",Instant.parse("2026-03-08T05:00:00Z"))).isEqualTo(Instant.parse("2026-03-08T07:30:00Z"));
    }
    @Test void intervalSchedulesFromNowNotLastMissedOccurrence(){
        var now=Instant.parse("2026-10-17T00:00:00Z");assertThat(OrganizerDirectoryWatchService.nextSchedule(OrganizerDirectoryWatchService.Mode.INTERVAL,5,"02:00","Asia/Shanghai",now)).isEqualTo(now.plusSeconds(300));
    }
    @Test void realDirectoryNotificationsAreSharedAndRemovedWithRules()throws Exception{
        try(var events=new OrganizerDirectoryEvents()){
            UUID a=UUID.randomUUID(),b=UUID.randomUUID();assertThat(events.ensure(a,root)).isTrue();assertThat(events.ensure(a,root)).isFalse();assertThat(events.ensure(b,root)).isTrue();
            Files.writeString(root.resolve("fresh.txt"),"new file");var notified=new HashSet<UUID>();
            org.awaitility.Awaitility.await().atMost(Duration.ofSeconds(15)).untilAsserted(()->{notified.addAll(events.changed());assertThat(notified).contains(a,b);});
            events.retain(Set.of(b));Files.writeString(root.resolve("second.txt"),"another file");
            org.awaitility.Awaitility.await().atMost(Duration.ofSeconds(15)).untilAsserted(()->assertThat(events.changed()).contains(b).doesNotContain(a));
            events.retain(Set.of());assertThat(events.changed()).isEmpty();
        }
    }
}
