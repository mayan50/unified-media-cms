-- Local counters protect concurrent manual requests; provider account remains authoritative.
CREATE TABLE web_search_hourly_budget (
    provider varchar(100) NOT NULL,
    hour timestamptz NOT NULL,
    used integer NOT NULL DEFAULT 0 CHECK (used >= 0),
    PRIMARY KEY (provider, hour)
);
