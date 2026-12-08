# Contributing

Thanks for your interest in the Leek Wars generator! Bug reports and pull requests are welcome.

- **Bugs**: open an issue with a scenario (see [Scenario format](README.md#scenario-format)), the
  AIs it uses, what you expected and what you got. The [Leek Wars forum](https://leekwars.com/forum)
  works too.
- **Security issues**: never in a public issue, see [SECURITY.md](SECURITY.md).
- **Pull requests**: keep them focused, add a test in `src/test/java/test/` and run
  `gradle :test` (Java 25, after `sh libs/fetch-isolate.sh`) before submitting. The `master`
  branch is deployed to the game servers, so a change must keep fights deterministic (same seed,
  same fight) and must not change existing fights, except for the bug it fixes. The LeekScript
  language lives in its own repository, [leekscript](https://github.com/leek-wars/leekscript).
- **Local tests and benchmarks**: tests that read an AI or a client folder take it from
  `LEEK_AI_ROOT` (LeekScript), `LEEK_AI_JS_ROOT`, `LEEK_AI_PY_ROOT` or `LEEK_CLIENT_ROOT`, and are
  skipped without it. Benchmarks and probes only run with their variable set to `1`
  (`OPS_BENCH`, `LANGUAGES_BENCH`, `FIGHT_BENCH`, `STDLIB_BENCH`, `HOST_CALL_BENCH`).

By contributing, you agree that your contribution is licensed under the [MIT License](LICENSE)
of this project, and you certify that you wrote it or have the right to submit it
([Developer Certificate of Origin](https://developercertificate.org/)): add a
`Signed-off-by: Your Name <email>` line to your commits (`git commit -s`).
