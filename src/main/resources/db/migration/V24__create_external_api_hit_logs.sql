-- V24: Persistent external API hit audit log for MSME Update (bv008), GST to Company (bv010/Deepvue), and PAN to GST (bv012)
CREATE TABLE IF NOT EXISTS external_api_hit_logs (
    id BIGSERIAL PRIMARY KEY,
    api_type VARCHAR(40) NOT NULL,
    provider VARCHAR(30) NOT NULL,
    endpoint VARCHAR(150),
    identifier VARCHAR(30),
    call_date DATE NOT NULL,
    called_at TIMESTAMP NOT NULL DEFAULT CURRENT_TIMESTAMP,
    http_status INT,
    success BOOLEAN NOT NULL DEFAULT FALSE,
    latency_ms BIGINT,
    error_message TEXT
);

CREATE INDEX IF NOT EXISTS idx_ext_api_hit_logs_call_date ON external_api_hit_logs(call_date);
CREATE INDEX IF NOT EXISTS idx_ext_api_hit_logs_date_type ON external_api_hit_logs(call_date, api_type);

-- Backfill historical MSME hits once (excluding local LIMIT_REACHED placeholders that did not call RPACPC)
INSERT INTO external_api_hit_logs (api_type, provider, endpoint, identifier, call_date, called_at, http_status, success, error_message)
SELECT 'MSME_UPDATE',
       'RPACPC',
       '/services/bv008',
       COALESCE(NULLIF(TRIM(pan_number), ''), NULLIF(TRIM(gstin), '')),
       call_date,
       call_timestamp,
       http_status,
       CASE WHEN status IN ('SUCCESS', 'NO_RECORD') THEN TRUE ELSE FALSE END,
       error_message
FROM msme_api_logs
WHERE status != 'LIMIT_REACHED'
  AND NOT EXISTS (SELECT 1 FROM external_api_hit_logs LIMIT 1);
