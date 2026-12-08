package com.unifiedmedia.cms.plugin;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import java.time.*;

@Service
public class WebSearchBudget {
    private final JdbcTemplate jdbc;
    public WebSearchBudget(JdbcTemplate jdbc){this.jdbc=jdbc;}
    private String month(){return YearMonth.now(ZoneOffset.UTC).toString();}
    public int used(String provider){return jdbc.queryForObject("SELECT COALESCE((SELECT used FROM web_search_budget WHERE provider=? AND month=?),0)",Integer.class,provider,month());}
    /** Separate transaction commits BEFORE remote I/O; crashes/failures count conservatively. */
    @Transactional
    public void reserve(String provider,Integer limit,Integer hourlyLimit){
        String month=month();
        jdbc.update("INSERT INTO web_search_budget(provider,month) VALUES (?,?) ON CONFLICT DO NOTHING",provider,month);
        var row=jdbc.queryForMap("SELECT used,last_request FROM web_search_budget WHERE provider=? AND month=? FOR UPDATE",provider,month);
        if(limit!=null&&((Number)row.get("used")).intValue()>=limit)throw new WebSearchBudgetFailure(WebSearchBudgetFailure.Kind.MONTHLY);
        if(hourlyLimit!=null){
            var hour=java.sql.Timestamp.from(Instant.now().truncatedTo(java.time.temporal.ChronoUnit.HOURS));
            jdbc.update("INSERT INTO web_search_hourly_budget(provider,hour) VALUES (?,?) ON CONFLICT DO NOTHING",provider,hour);
            int used=jdbc.queryForObject("SELECT used FROM web_search_hourly_budget WHERE provider=? AND hour=? FOR UPDATE",Integer.class,provider,hour);
            if(used>=hourlyLimit)throw new WebSearchBudgetFailure(WebSearchBudgetFailure.Kind.HOURLY);
            jdbc.update("UPDATE web_search_hourly_budget SET used=used+1 WHERE provider=? AND hour=?",provider,hour);
        }
        jdbc.update("UPDATE web_search_budget SET used=used+1,last_request=CURRENT_TIMESTAMP WHERE provider=? AND month=?",provider,month);
    }
}
