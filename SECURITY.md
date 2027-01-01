# Security Policy

## Supported Versions

`verity4j` is currently in pre-release (`0.9.0-SNAPSHOT`). Security fixes are applied to the latest `main` branch and included in upcoming releases.

| Version | Supported |
| :--- | :--- |
| `0.9.x` / `main` | Yes |

## Reporting a Vulnerability

Please **do not** report security vulnerabilities through public GitHub issues.

Instead, report vulnerabilities privately through GitHub Security Advisories:

* **Private advisory form:** https://github.com/dashingsat/verity4j/security/advisories/new

Please include as much of the following as possible to help reproduce and assess the issue quickly:

* Affected module(s) (`verity4j-api`, `verity4j-core`, `verity4j-temporal`, `verity4j-temporal-testing`, or `verity4j-examples`)
* JDK version and environment details
* A minimal reproducing example or test case (for example, a malicious `v4j1_` token, a purity-rule bypass, or an unsafe deserialization payload)
* Expected vs. observed behavior and potential security impact

## Response Expectations

* Initial acknowledgment within **72 hours**.
* Confirmation, remediation timeline, or follow-up questions within **7 days**.
* Coordinated disclosure once a fix is verified and released.

## Scope Notes

`verity4j-core` and `verity4j-temporal-testing` are intended for test and CI environments (`testImplementation`), while `verity4j-api` and `verity4j-temporal` are intended for production classpaths (`implementation`). Issues affecting deserialization safety (e.g., `ChoiceTape` token decoding, `ObservedTransition` JSON deserialization), classpath isolation, or soundness bypasses in `PurityRules` and `StateImmutabilityValidator` are all in scope.
