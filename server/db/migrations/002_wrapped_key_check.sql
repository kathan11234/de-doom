-- 002: PostgreSQL regexes allow at most 255 repetitions, so the {16,256} bound in 001 made every
-- insert into credentials and recovery fail. Same rule as before, written as a length check plus
-- a character check. (The tables were empty when this was found; nothing to rewrite.)

ALTER TABLE dedoom.credentials
    DROP CONSTRAINT credentials_wrapped_format,
    ADD CONSTRAINT credentials_wrapped_format
        CHECK (octet_length(wrapped_key) BETWEEN 16 AND 256 AND wrapped_key ~ '^[A-Za-z0-9_-]+$');

ALTER TABLE dedoom.recovery
    DROP CONSTRAINT recovery_wrapped_format,
    ADD CONSTRAINT recovery_wrapped_format
        CHECK (octet_length(wrapped_key) BETWEEN 16 AND 256 AND wrapped_key ~ '^[A-Za-z0-9_-]+$');
