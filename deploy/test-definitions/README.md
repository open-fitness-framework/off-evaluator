# Test definitions

Supported assertion definitions of the CI test environment (`OVA_DEFINITIONS_DIR`, mounted read-only by
`deploy/compose.test.yml`). Copied unchanged from the OFF specification, Appendix A
(`spec/0.3/examples/appendix-a/definitions/` at commit `d69fd1d5b8c2be84899d740e07b7e27d1340c99a`):

- `attribute-completeness-1.0.json`: the §7.3 example definition, checked by the OVA's built-in plug-in;
- `schema-conformity-1.0.json`: the schema conformity definition, generic checks only.

Do not reformat: the trust policy of the E2E tests pins these files by digest. Only `*.json` files are
read; this README is ignored.
