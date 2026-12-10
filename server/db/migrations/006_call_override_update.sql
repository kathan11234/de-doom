-- 006: call overrides could not be written through the API at all. records.write locks the row
-- (SELECT ... FOR UPDATE), which needs an UPDATE privilege, and a resend after a lost response
-- updates client_at. Final review of the server-db branch, 2026-12-10.
GRANT UPDATE (client_at, updated_at, rev) ON dedoom.call_overrides TO dedoom_app;
