Exact bytes of examples of the OFF specification, used as test input.

Copied unchanged from
https://github.com/open-fitness-framework/off-specification/tree/d69fd1d5b8c2be84899d740e07b7e27d1340c99a/spec/0.3/examples/appendix-a/

appendix-a/trust-policy.json: the trust policy of Appendix A.3. It holds public keys only.
appendix-a/profile.json: the fitness profile of Appendix A.
appendix-a/report.credential.json: the unsigned report credential of Appendix A (no JWS, no key);
  tests sign variants of it with keys generated at test time.
appendix-a/definitions/attribute-completeness-1.0.json: the §7.3 example definition
  (SHA-256 9e2efca934af8ac63cd33de17381b3641b0ef24031fb6eeb06e216d3099e282d).
appendix-a/definitions/schema-conformity-1.0.json: the schema conformity definition of Appendix A.

Do not reformat: tests depend on the exact bytes.
