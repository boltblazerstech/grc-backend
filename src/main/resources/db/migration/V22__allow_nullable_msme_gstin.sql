-- Allow PAN-only MSME records (where GSTIN is not supplied on lookup)
ALTER TABLE msme_details ALTER COLUMN gstin DROP NOT NULL;
