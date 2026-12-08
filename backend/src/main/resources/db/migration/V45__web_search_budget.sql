-- Persistent conservative reservations, shared across engines and key replacement.
CREATE TABLE web_search_budget (
 provider varchar(100) NOT NULL,
 month varchar(7) NOT NULL,
 used integer NOT NULL DEFAULT 0 CHECK(used>=0),
 last_request timestamptz,
 PRIMARY KEY(provider,month)
);
