-- PROJ-5: indexes for the policy administration API (AC-39).
-- Equality on policy_id uses the database's collation (deterministic: equal means identical bytes);
-- only the list of policies is ordered by byte order, through its own COLLATE "C" index.

-- a version by digest alone within an organisation: the policy id is part of the bytes
CREATE INDEX policy_version_org_digest ON policy_version (organisation, digest);

-- one entry per policy id in byte order ("skip to the next id" scan)
CREATE INDEX policy_version_org_policy_bytes ON policy_version (organisation, policy_id COLLATE "C");

-- the versions of one policy, newest first
CREATE INDEX policy_version_org_policy_seq ON policy_version (organisation, policy_id, seq);

-- the newest version of a policy that is not retired
CREATE INDEX policy_version_org_policy_live ON policy_version (organisation, policy_id, seq) WHERE NOT retired;
