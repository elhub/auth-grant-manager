--liquibase formatted sql
--changeset elhub:59
ALTER TYPE auth.authorization_party_type ADD VALUE 'System';

ALTER TABLE auth_v1.authorization_audit_log
    DROP COLUMN changed_by,
    DROP COLUMN value_before,
    ADD COLUMN changed_by_principal UUID NOT NULL REFERENCES auth.authorization_party (id),
    ADD COLUMN changed_by_actor UUID NOT NULL REFERENCES auth.authorization_party (id);
