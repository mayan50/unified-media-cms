package com.unifiedmedia.cms.product;

import org.springframework.scheduling.support.CronExpression;
import java.time.*;
import java.util.*;

/** One parser for preview, validation and actual scheduling. No external calls or rule writes. */
public final class OrganizerCronSchedule {
    private OrganizerCronSchedule() {}
    public record Preview(List<Instant> nextRuns) {}
    public static ZoneId zone(String value) {
        try {
            if(value==null||value.length()>80)throw new IllegalArgumentException();
            return ZoneId.of(value);
        } catch(RuntimeException invalid) {throw new IllegalArgumentException("时区无效，例如 Asia/Shanghai");}
    }
    public static Instant next(String expression,String timeZone,Instant after) {
        var zone=zone(timeZone);
        CronExpression cron;
        try {
            if(expression==null||expression.isBlank()||expression.length()>200)throw new IllegalArgumentException();
            cron=CronExpression.parse(expression.trim());
        } catch(RuntimeException invalid) {throw new IllegalArgumentException("Cron 表达式无效，请按 秒 分 时 日 月 周 填写6段，不包含年份");}
        var next=cron.next(after.atZone(zone));
        if(next==null)throw new IllegalArgumentException("此计划没有可执行的日期，请检查日期和星期设置");
        return next.toInstant();
    }
    public static Preview preview(String expression,String timeZone,Instant after) {
        var times=new ArrayList<Instant>();
        for(int i=0;i<5;i++){after=next(expression,timeZone,after);times.add(after);}
        return new Preview(List.copyOf(times));
    }
}
