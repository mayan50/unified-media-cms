-- Failure reasons are separate from successful results; retain V53's result/state invariant.
ALTER TABLE pipeline_internet_supplements ADD COLUMN failure_code varchar(32);
ALTER TABLE pipeline_internet_supplements ADD CONSTRAINT ck_internet_failure_code
CHECK (failure_code IS NULL OR (state='FAILED' AND failure_code IN (
 'CONFIGURATION','AUTHENTICATION','BILLING','UNSUPPORTED','RATE_LIMITED','UNAVAILABLE',
 'REJECTED','INVALID_RESPONSE','CANCELLED','TIMEOUT','CONNECTION','INPUT_LIMIT','OUTPUT_LIMIT','EMPTY_RESPONSE','CLOSED'
)));
