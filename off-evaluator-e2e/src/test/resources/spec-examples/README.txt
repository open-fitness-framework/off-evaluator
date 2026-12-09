Exact bytes of examples of the OFF specification, used as test input.

Copied unchanged from
https://github.com/open-fitness-framework/off-specification/tree/d69fd1d5b8c2be84899d740e07b7e27d1340c99a/spec/0.3/examples/appendix-a/

appendix-a/trust-policy.json: the trust policy of Appendix A.3. It holds public keys only; the E2E
  tests replace them with a key generated at test time.
appendix-a/profile.json: the fitness profile of Appendix A.
appendix-a/report.credential.json: the unsigned report credential of Appendix A (no JWS, no key);
  tests sign variants of it with keys generated at test time.

The definitions the OVA supports in the E2E environment are in deploy/test-definitions/ (mounted
into the container); the trust policy above pins them by digest.

Do not reformat: tests depend on the exact bytes.
