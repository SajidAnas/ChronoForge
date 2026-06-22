-- Chronoforge: a single jobs table that is BOTH the durable source of truth AND the queue.
-- There is no Redis; workers claim rows with SELECT ... FOR UPDATE SKIP LOCKED.

CREATE TABLE jobs (
    id              UUID         PRIMARY KEY,
    idempotency_key TEXT         UNIQUE,
    type            TEXT         NOT NULL,
    status          TEXT         NOT NULL DEFAULT 'PENDING',
    payload         JSONB        NOT NULL,
    result          JSONB,
    error           TEXT,
    attempts        INT          NOT NULL DEFAULT 0,
    max_attempts    INT          NOT NULL DEFAULT 3,
    run_after       TIMESTAMPTZ  NOT NULL DEFAULT now(),
    locked_until    TIMESTAMPTZ,
    locked_by       TEXT,
    created_at      TIMESTAMPTZ  NOT NULL DEFAULT now(),
    updated_at      TIMESTAMPTZ  NOT NULL DEFAULT now(),
    started_at      TIMESTAMPTZ,
    completed_at    TIMESTAMPTZ
);

-- Claim hot path: fetch the oldest PENDING job whose run_after has passed.
-- Partial index keeps it tiny (only claimable rows) and pre-sorted by run_after.
CREATE INDEX idx_jobs_claim ON jobs (run_after) WHERE status = 'PENDING';

-- Reaper hot path: find RUNNING jobs whose visibility lock expired (a crashed worker).
CREATE INDEX idx_jobs_reaper ON jobs (locked_until) WHERE status = 'RUNNING';

-- List / filter endpoints.
CREATE INDEX idx_jobs_status_created ON jobs (status, created_at DESC);
