# Contributing to `verity4j`

Thank you for your interest in contributing to `verity4j`! This project brings explicit-state model checking, LTL fairness, static purity, and choice-tape property testing to native Java 21+.

## Prerequisites

* **JDK 21+** (all modules compile with `--release 21`)
* No external Gradle installation is required; use the bundled wrapper (`./gradlew` on macOS/Linux, `gradlew.bat` on Windows).

## Building & Testing Locally

Run the full multi-module verification, Javadoc, purity, classpath-isolation, mutation-gate, and documentation-integrity suite:

```bash
./gradlew check
```

Run the scaling benchmarks (excluded from default `check` to keep CI fast):

```bash
./gradlew benchmark
```

Publish all four library modules locally to `~/.m2/repository`:

```bash
./gradlew publishToMavenLocal
```

## Module Boundaries & Design Rules

When contributing code, please respect the strict module boundaries enforced by automated tests:

* **`verity4j-api` (`io.verity4j.api`):** Zero third-party compile or runtime dependencies. Holds annotations (`io.verity4j.core.annotation.*`) and effect/outcome primitives (`io.verity4j.core.effect.*`).
* **`verity4j-core` (`io.verity4j.core`):** Zero `io.temporal.*` dependencies, and ArchUnit stays encapsulated behind `implementation` scope (never exposed in public signatures).
* **`verity4j-temporal` (`io.verity4j.temporal`):** Production Temporal runtime bridge only. Zero dependencies on `verity4j-core`, ArchUnit, or `temporal-testing`.
* **`verity4j-temporal-testing` (`io.verity4j.temporal.testing`):** Test-only conformance and purity helpers. Zero JPMS split packages against `verity4j-temporal`.
* **`verity4j-examples`:** Keep production showcase specs (`src/main/java`) free of verification/testing dependencies; place closed-world composition specs and test drivers in `src/test/java`.

## Pull Request Guidelines

1. **Open an issue first for substantial changes** (new annotations, fairness semantics, or breaking API changes) so we can align on the specification before implementation.
2. **Test soundness, not just happy paths:** Verification-engine changes must include paired positive, negative/boundary, adversarial, and anti-vacuous mutation tests proving the verifier catches broken specs rather than passing vacuously.
3. **Preserve determinism:** Changes to `JavaModelChecker`, `SymmetryCanonicalizer`, `CanonicalSerializer`, or `ChoiceTape` must preserve deterministic `StateGraph.fingerprint()` hashes across single-worker and multi-worker runs.
4. **Keep Javadocs clean:** `./gradlew check` enforces `javadoc` generation across all four library modules.
5. **Keep docs synchronized:** `DocumentationIntegrityTest` checks that documented FQNs resolve on the classpath and embedded `v4j1_` replay tokens remain live and reproducible.

## Releasing & Signing (Maintainers)

All four library modules support GPG signing via Gradle's `signing` plugin. Non-`SNAPSHOT` releases published to a remote Maven repository require an ASCII-armored GPG key supplied via Gradle properties (`-PsigningInMemoryKey=...`, `-PsigningInMemoryKeyPassword=...`) or environment variables (`SIGNING_KEY`, `SIGNING_PASSWORD`). Local `./gradlew check` and `./gradlew publishToMavenLocal` runs do not require signing keys.

## License

By contributing to `verity4j`, you agree that your contributions will be licensed under the [Apache License, Version 2.0](LICENSE).
