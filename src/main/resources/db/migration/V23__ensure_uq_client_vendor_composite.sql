-- V23: Ensure legacy single-client constraint uq_vendor_gstin is dropped
-- so shared suppliers can be mapped to multiple clients cleanly under uq_client_vendor.

ALTER TABLE client_vendor_mappings DROP CONSTRAINT IF EXISTS uq_vendor_gstin;
DROP INDEX IF EXISTS uq_vendor_gstin;

DELETE FROM client_vendor_mappings a
USING client_vendor_mappings b
WHERE a.id < b.id
  AND a.client_id = b.client_id
  AND a.vendor_gstin = b.vendor_gstin;

DO $$
BEGIN
    IF NOT EXISTS (
        SELECT 1
        FROM pg_constraint
        WHERE conname = 'uq_client_vendor'
          AND conrelid = 'client_vendor_mappings'::regclass
    ) THEN
        ALTER TABLE client_vendor_mappings
            ADD CONSTRAINT uq_client_vendor UNIQUE (client_id, vendor_gstin);
    END IF;
END $$;
