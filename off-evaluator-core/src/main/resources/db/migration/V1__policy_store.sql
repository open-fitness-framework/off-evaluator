-- PROJ-4: the trust policy store.
-- Policy versions are write-once: the exact bytes never change; retiring only sets "retired".
-- Who acted and when lives in policy_change only, never inside a policy.

CREATE TABLE policy_version (
    -- running number: the publication order of the store
    seq          bigint GENERATED ALWAYS AS IDENTITY PRIMARY KEY,
    organisation text    NOT NULL CHECK (char_length(organisation) BETWEEN 1 AND 255),
    policy_id    text    NOT NULL,
    version      text    NOT NULL,
    -- SHA-256 of the exact bytes (lower-case hex), Section 4.3: a byte digest, not JCS
    digest       text    NOT NULL CHECK (digest ~ '^[0-9a-f]{64}$'),
    content      bytea   NOT NULL,
    size         integer NOT NULL CHECK (size BETWEEN 0 AND 16777216 AND size = octet_length(content)),
    kind         text    NOT NULL CHECK (kind IN ('published', 'generated')),
    retired      boolean NOT NULL DEFAULT false,
    CONSTRAINT policy_version_digest_unique UNIQUE (organisation, policy_id, digest),
    CONSTRAINT policy_version_version_unique UNIQUE (organisation, policy_id, version)
);

CREATE TABLE policy_change (
    seq         bigint GENERATED ALWAYS AS IDENTITY PRIMARY KEY,
    version_seq bigint      NOT NULL REFERENCES policy_version (seq) ON DELETE RESTRICT,
    action      text        NOT NULL CHECK (action IN ('published', 'generated', 'retired')),
    sub         text        NOT NULL CHECK (char_length(sub) BETWEEN 1 AND 255),
    changed_at  timestamptz NOT NULL
);

-- exactly one record for the addition and at most one for the retirement of a version
CREATE UNIQUE INDEX policy_change_added_unique ON policy_change (version_seq) WHERE action <> 'retired';
CREATE UNIQUE INDEX policy_change_retired_unique ON policy_change (version_seq) WHERE action = 'retired';

-- ova pseudonymise looks records up by sub across all organisations
CREATE INDEX policy_change_sub ON policy_change (sub);
