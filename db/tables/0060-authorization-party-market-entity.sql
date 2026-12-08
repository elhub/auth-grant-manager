--liquibase formatted sql
--changeset elhub:60
ALTER TYPE auth.authorization_party_type
    RENAME VALUE 'OrganizationEntity' TO 'MarketEntity';
