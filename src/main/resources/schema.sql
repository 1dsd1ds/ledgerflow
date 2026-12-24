CREATE TABLE IF NOT EXISTS scope_state (
 merchant VARCHAR(8) PRIMARY KEY, rev INT NOT NULL DEFAULT 0, completed INT NOT NULL DEFAULT 0,
 queued INT NOT NULL DEFAULT 0, failed INT NOT NULL DEFAULT 0, INDEX ix_queue(queued,merchant)
);
INSERT INTO scope_state(merchant) VALUES ('M01'),('M02') ON DUPLICATE KEY UPDATE rev=rev;

CREATE TABLE IF NOT EXISTS imports (
 merchant VARCHAR(8) NOT NULL, rev INT NOT NULL, source_kind VARCHAR(10) NOT NULL,
 row_count INT NOT NULL, actor VARCHAR(48) NOT NULL, created_at TIMESTAMP DEFAULT CURRENT_TIMESTAMP,
 PRIMARY KEY(merchant,rev)
);

CREATE TABLE IF NOT EXISTS evidence (
 merchant VARCHAR(8) NOT NULL, source_kind VARCHAR(10) NOT NULL, source_id VARCHAR(48) NOT NULL,
 txn VARCHAR(48) NOT NULL, ref_id VARCHAR(48) NOT NULL, flow_type VARCHAR(8) NOT NULL,
 amount BIGINT NOT NULL, outcome VARCHAR(10) NOT NULL, rev INT NOT NULL,
 PRIMARY KEY(merchant,source_kind,source_id), INDEX ix_evidence(merchant,txn)
);

CREATE TABLE IF NOT EXISTS recon_run (
 merchant VARCHAR(8) NOT NULL, rev INT NOT NULL, worker VARCHAR(64) NOT NULL,
 total INT NOT NULL, diffs INT NOT NULL, duplicates INT NOT NULL, elapsed_ms BIGINT NOT NULL,
 created_at TIMESTAMP DEFAULT CURRENT_TIMESTAMP, PRIMARY KEY(merchant,rev)
);

CREATE TABLE IF NOT EXISTS result_line (
 merchant VARCHAR(8) NOT NULL, rev INT NOT NULL, txn VARCHAR(48) NOT NULL, category VARCHAR(24) NOT NULL,
 flow_type VARCHAR(8) NOT NULL, local_amount BIGINT, channel_amount BIGINT,
 copies INT NOT NULL, ticket_state VARCHAR(16) NOT NULL,
 PRIMARY KEY(merchant,rev,txn), INDEX ix_category(merchant,rev,category)
);

CREATE TABLE IF NOT EXISTS ticket (
 merchant VARCHAR(8) NOT NULL, txn VARCHAR(48) NOT NULL, category VARCHAR(24) NOT NULL,
 state VARCHAR(16) NOT NULL, version INT NOT NULL, PRIMARY KEY(merchant,txn)
);

CREATE TABLE IF NOT EXISTS audit_event (
 merchant VARCHAR(8) NOT NULL, txn VARCHAR(48) NOT NULL, version INT NOT NULL, rev INT NOT NULL,
 state VARCHAR(16) NOT NULL, actor VARCHAR(64) NOT NULL, note VARCHAR(240) NOT NULL,
 created_at TIMESTAMP DEFAULT CURRENT_TIMESTAMP, PRIMARY KEY(merchant,txn,version)
);

CREATE TABLE IF NOT EXISTS recon_part (
 merchant VARCHAR(8) NOT NULL, rev INT NOT NULL, part_no INT NOT NULL,
 lo VARCHAR(48) NOT NULL, hi VARCHAR(48) NOT NULL, phase VARCHAR(12) NOT NULL,
 worker VARCHAR(64), total INT DEFAULT 0, diffs INT DEFAULT 0, duplicates INT DEFAULT 0,
 started_ms BIGINT NOT NULL, PRIMARY KEY(merchant,rev,part_no),
 INDEX ix_ready(phase,merchant,rev,part_no)
);
CREATE TABLE IF NOT EXISTS recon_delta (
 merchant VARCHAR(8) NOT NULL, rev INT NOT NULL, txn VARCHAR(48) NOT NULL,
 category VARCHAR(24) NOT NULL, state VARCHAR(16) NOT NULL, version INT NOT NULL,
 PRIMARY KEY(merchant,rev,txn)
);
CREATE TABLE IF NOT EXISTS event_outbox (
 event_id VARCHAR(96) PRIMARY KEY, merchant VARCHAR(8) NOT NULL, rev INT NOT NULL,
 txn VARCHAR(48) NOT NULL, version INT NOT NULL, state VARCHAR(16) NOT NULL,
 delivery VARCHAR(10) NOT NULL DEFAULT 'PENDING', attempts INT NOT NULL DEFAULT 0,
 due_ms BIGINT NOT NULL DEFAULT 0, INDEX ix_send(delivery,due_ms,event_id),
 INDEX ix_event_merchant(merchant,delivery)
);
CREATE TABLE IF NOT EXISTS event_inbox (
 event_id VARCHAR(96) PRIMARY KEY, merchant VARCHAR(8) NOT NULL,
 txn VARCHAR(48) NOT NULL, state VARCHAR(16) NOT NULL, version INT NOT NULL,
 received_at TIMESTAMP DEFAULT CURRENT_TIMESTAMP, INDEX ix_receipts(merchant)
);
