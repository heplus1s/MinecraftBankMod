# BankMod review.7 reconstructed base

Authoritative input: bankmod-1.0.31-lightunit-review.7.jar, SHA-256
`06d4aeb3e7c3270e39ad1b3ffc9f149348e4ca6dd775ae05b1e6147bfcb1025d`.
The retained artifact declares `1.0.31-acceptance.1` internally; this document identifies the reviewed input by exact artifact hash, not filename or internal version alone.

- `SOURCE-PROVENANCE.tsv` identifies original Java copies with whole class-family byte equality, original source normalized against the retained mixin, recovered narrow deltas to original source, and reconstructed files.
- The original `BotRedemption.java` and `ModuleAccounts.java` match their retained class families byte for byte after compiling with ECJ targeting Java 17 and remapping from Yarn named to intermediary. The original online transaction and former-owner revocation method bodies in `BankBooks.java` were not modified.
- `BankBooks.java` keeps the older, readable original and applies only real differences identified from its retained class: declined buyout revocation, worker death estate/mandates, estate-aware authorization, estate personal-currency treasury accounting, and the worker Arcade escrow name. In the reconstructed outer class, every method and field matches the retained normalized ASM representation (excluding debug and frames, and comparing synthetic lambda references by body to account for renumbering).
- The `LightUnitArcadeSettlement` adapter's sole retained delta removes the QA system-property gate. The adapter still restricts calls to the legitimate Arcade provider and current server thread. The recovered Bank ledger uses `arcadehall_light_units`, not the QA escrow name; no machine-specific QA path was found.
- Fresh compile/remap preserves all 183 retained class names and 168 exact class byte sequences. Differences from the retained original JAR are deliberately not described as original source or original artifact bytes.
- Five isolated in-memory contract tests pass both against recompiled Java and against the retained remapped artifact: exact death estate and repeat/reload behavior, declined buyout mandates, redemption idempotence, and the two Arcade custody tests. No world was loaded.
