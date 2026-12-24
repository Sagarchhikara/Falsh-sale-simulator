# Rules for the coding agent

1. Read docs/SPEC.md before every phase. If the code and the spec
   disagree, stop and ask.
2. Build only the current phase. Don't add features, tables or
   libraries that the spec doesn't mention.
3. Write the test for each "Done when" line, and see it fail before
   writing the code that makes it pass.
4. Run concurrency tests on real PostgreSQL with Testcontainers.
   Never use H2 or mocks for them.
5. Never fix a concurrency bug with synchronized, a Java lock, a sleep
   or a retry loop. The database must enforce the rule.
6. Use JdbcClient and explicit SQL. Don't add JPA or Hibernate.
7. Check the Spring Boot 4.2 docs, because many examples are for 3.x.
8. Never invent benchmark numbers. Leave them empty until measured.
9. End each phase with: what changed, the tests run and their results,
   and three questions Sagar should be able to answer.
10. Sagar writes the bodies of NaiveStrategy, RowLockStrategy,
   AtomicStrategy and the expiry query by hand. Create the interface,
   the empty classes and the failing tests, then stop and tell him.
   Review his code when he asks, and give hints before full answers.
11. The race page must match docs/race-demo.png in layout and colours.
   The numbers in that picture are samples; never hard-code them.
12. Never commit secrets, and ask before running anything that deletes
   data or files.
