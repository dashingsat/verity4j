# `temporal-verified-java`

**A Native Standard Java 21 LTS Formal Verification Framework for Stateful & Concurrent Workflows — where one pure Java class is both the formally verified specification and the production transition logic.**

`temporal-verified-java` eliminates the two-language spec-to-code gap by combining **TLA+/TLC-grade model checking** with **Blood-inspired explicit typed effects, static purity, and shrinkable choice-tape property testing** directly inside Standard Java and JUnit 5.

The core verification engine (`verifier-core`) is **100% framework-agnostic** (zero `io.temporal.*` dependency) and can verify any stateful Java system (Temporal, Spring Boot, Kafka, Restate, or custom engines), paired with a dedicated Temporal adapter (`verifier-temporal`) and end-to-end showcases (`example-agent-approval`).

---

## Core Capabilities

### 1. Exhaustive Model Checking & LTL Liveness (`verifier-core`)
- **Single-Source Executable Specs:** Write one pure Java class (`@VerifiedWorkflow`) using immutable Java `record` states (free structural equality/hashing), `@InitialState` (single `S` or multi-root `Set<S>` / `List<S>` / `Stream<S>`), and `@Action` methods with finite domains inferred from `Enum`, `boolean`, `@Range`, and `@Domain`.
- **Safety, Monotonicity & First-Class Idempotence:** Exhaustive BFS (serial or deterministic level-synchronous parallel `workers(n)`) verifies `@Invariant`, `@StepInvariant` (`[][A]_v`), `@Absorbing` terminal states, and structural `@Action(idempotent = true)` across every reachable state.
- **Weak & Strong Fairness + Full LTL Over Fair SCCs:** `LivenessChecker` implements recursive Emerson-Lei / Tarjan Strongly Connected Components (SCC) elimination supporting both `Fairness.WEAK` (`WF`) and `Fairness.STRONG` (`SF`), grouped fairness (`fairGroup`), deadlock detection, `@Eventually` (`<>Q`), `@LeadsTo` (`P ~> Q`), `@AlwaysEventually` (`[]<>P`), and `@EventuallyAlways` (`<>[]P`) with minimal lasso counterexamples.
- **Partitioned Symmetry Reduction & Spec Fingerprinting:** `@Symmetric(group = "...")` reduces multi-actor state spaces while preserving partial symmetry, and `StateGraph.fingerprint()` computes a deterministic cross-JVM 64-char SHA-256 behavioral digest.

### 2. Blood-Inspired Typed Effects, Failure Algebra, Purity & Tier-2 Property Testing (`verifier-core`)
- **Explicit Typed Effects & Dead-Effect Auditing:** Side effects are returned as typed `sealed interface` ADTs via `StepResult<S, E>`, dispatched exhaustively via `EffectDispatcher<E, R>`, and audited by `DeadEffectAuditor` to flag unreachable effect subtypes.
- **Sealed Failure Algebra (`Outcome<T, E>`):** Explicit `Succeeded | CleanFailure | AmbiguousTimeout | TransientFailure` domain boundary handled via exhaustive Java 21 pattern-matching `switch`.
- **Framework-Agnostic Static Purity (`PurityRules`):** ArchUnit rules (`PurityRules.forPackage(...).forbidPackages(...).allowAdditionalValueTypes(...).check()`) enforce zero hidden I/O, network, clocks, randomness, mutable fields, or forbidden framework imports inside pure spec packages.
- **Tier-2 Stateful Property Exploration (`ChoiceTape` + `PropertyExplorer`):** Explores unbounded `@Arbitrary` domains (`BigDecimal`, `String`, wide ranges) with automatic delta-debugging counterexample shrinking and compact, deterministic `vw1_<base64>` replay tokens (`PropertyExplorer.replay`).

### 3. Temporal Runtime Conformance & Exhaustive Effect Dispatch (`verifier-temporal`)
- **Automatic `@Goal` Conformance Replay:** `JavaModelChecker` synthesizes shortest-path `@Goal` traces in memory; `TemporalConformanceRunner` replays every goal in isolated Temporal `TestWorkflowEnvironment` instances.
- **Exhaustive Effect Execution:** `TemporalEffectRunner` dispatches every emitted `StepResult.effects()` entry in FIFO order through an exhaustive `EffectDispatcher`.
- **Sub-Millisecond Live Conformance:** `TraceConformanceVerifier` validates real Temporal execution traces against the verified `StateGraph` in **`< 1.0 ms`**.

---

## Module Layout

```text
temporal-verified-java/
├── verifier-core/             # Pure Java 21 LTS verification engine & ArchUnit purity rules (ZERO io.temporal.* dependency)
│   └── io.verifiedworkflow.core
│       ├── annotation/        # @VerifiedWorkflow, @InitialState, @Action, Fairness, @Range, @Domain, @Arbitrary, @Symmetric, @Invariant, @StepInvariant, @Absorbing, @Eventually, @LeadsTo, @AlwaysEventually, @EventuallyAlways, @StatePredicate, @Goal
│       ├── effect/            # Effect, StepResult<S, E>, EffectHandler<E>, EffectDispatcher<E, R>, Outcome<T, E>
│       ├── engine/            # JavaModelChecker (serial & parallel BFS), DomainEnumerator, LivenessChecker (Emerson-Lei SF/WF + Tarjan SCC), SymmetryCanonicalizer, DeadEffectAuditor, StateGraph (SHA-256 fingerprint + Mermaid), TraceConformanceVerifier
│       ├── property/          # ChoiceTape (vw1_<base64> tokens), PropertyOptions, PropertyReport, PropertyExplorer (auto-shrinking)
│       └── purity/            # PurityRules (ArchUnit static purity & fluent builder)
├── verifier-temporal/         # Thin Temporal Java SDK conformance & effect-dispatch adapter
│   └── io.verifiedworkflow.temporal
│       ├── ObservedTransition # Jackson-serializable audit record emitted via Temporal @QueryMethod
│       ├── ReplayOutcome      # Observed trace + final state captured from Temporal replay
│       ├── TemporalEffectRunner       # FIFO EffectDispatcher runner for StepResult.effects() & Deque<E>
│       ├── TemporalConformanceDriver
│       └── TemporalConformanceRunner  # Replays every synthesized @Goal in isolated TestWorkflowEnvironment
└── example-agent-approval/    # Reference showcases & minimal interactive web UI
    └── com.example.verified
        ├── spec/              # AI Agent High-Risk Action Approval pure spec (ApprovalState, ApprovalEffect, Reviewer @Symmetric, AgentActionSpec, buggy baseline comparison)
        ├── lock/              # Multi-initial-state Strong Fairness & @AlwaysEventually showcase (FairLockSpec vs WeakFairLockSpec)
        ├── ledger/            # Tier-2 unbounded BigDecimal PropertyExplorer + shrinking showcase (LedgerRefundSpec vs LedgerRefundBuggySpec)
        ├── temporal/          # Thin Temporal shell (AgentActionWorkflowImpl dispatching ApprovalEffect via exhaustive switch + Outcome, SimulatedToolActivitiesImpl, AgentActionConformanceDriver)
        ├── app/DemoApp.java   # Local HTTP server + Temporal worker + <1ms live StateGraph conformance, SHA-256 fingerprint & symmetry telemetry
        └── resources/web/index.html  # Zero-dependency single-page interactive dashboard
```

---

## Reference Showcases (`example-agent-approval`)

1. **AI Agent High-Risk Action Approval (`com.example.verified.spec` + `.temporal`):**
   - Models 2-of-N distinct human quorum (`ALICE`, `BOB` marked `@Symmetric(group = "primary")`; `SEC_ONCALL` non-symmetric escalation-only), idempotent approvals, plan revision (`version 1 → 2` clearing stale approvals), two-stage fair SLA timers (`PendingReview → Escalated → Expired`), ambiguous tool timeout reconciliation (`executeTool` with Temporal `maximumAttempts = 1`, idempotent `probeToolStatus` and `compensateTool` with transport retries), and safe mid-flight `OperatorAbort` (`@LeadsTo(from = "abortPending", to = "abortSettled")`).
   - Exhaustively verifies **170 distinct states** (`< 170` with symmetry reduction enabled, `0` dead effects, identical SHA-256 `graphFingerprint()` across `workers = 1` and `workers = 4`) and replays all **11 `@Goal` traces** inside Temporal's `TestWorkflowEnvironment` + `WorkflowReplayer` history determinism checks.
2. **Strong Fairness Lock Contention (`com.example.verified.lock`):**
   - `FairLockSpec` vs. `WeakFairLockSpec` proves a multi-initial-state lock-contention model fails `@AlwaysEventually` (`[]<>P`) with a starvation lasso under `Fairness.WEAK` and passes cleanly under `Fairness.STRONG`.
3. **Unbounded `BigDecimal` Ledger Conservation (`com.example.verified.ledger`):**
   - `LedgerRefundSpec` vs. `LedgerRefundBuggySpec` verifies conservation of funds over `@Arbitrary BigDecimal` amounts with `PropertyExplorer`, automatically shrinking over-refund bugs via `ChoiceTape` and replaying them deterministically via `vw1_<base64>` tokens.

---

## Quick Start

> **Environment Note (macOS Homebrew OpenJDK):** Prefix Gradle commands with `JAVA_HOME=/opt/homebrew/opt/openjdk` (compiles Java 21 LTS bytecode via `options.release = 21`).

### 1. Run the Full Multi-Module Verification Suite (`130` Tests)

```bash
JAVA_HOME=/opt/homebrew/opt/openjdk gradle test
```

### 2. Launch the Interactive Local Web UI (Embedded Real-Time Temporal)

Starts `DemoApp`, verifies `AgentActionSpec` on startup, boots an embedded real-time Temporal engine (`useTimeskipping = false`), registers the worker on `verified-agent-approval-demo`, and serves the dashboard on `http://127.0.0.1:8080`:

```bash
JAVA_HOME=/opt/homebrew/opt/openjdk gradle :example-agent-approval:run
```

Optional custom port:

```bash
JAVA_HOME=/opt/homebrew/opt/openjdk gradle :example-agent-approval:run --args="--port 8081"
```

### 3. Connect to an External Local Temporal Server (`temporal server start-dev`)

```bash
JAVA_HOME=/opt/homebrew/opt/openjdk gradle :example-agent-approval:run --args="--temporal-address 127.0.0.1:7233"
```

### Local Web UI REST Endpoints (`DemoApp`)

| Method & Path | Description |
| :--- | :--- |
| `GET /` | Serves the single-page dashboard (`web/index.html`) |
| `GET /api/workflows` | Lists tracked workflows and verified `StateGraph` telemetry (`distinctStates`, `totalTransitions`, `graphFingerprint`, `symmetryReducedStates`) |
| `POST /api/workflows` | Starts an `AgentActionWorkflow` with selectable fault injection (`NORMAL`, `TIMEOUT_AFTER_APPLY`, `TIMEOUT_BEFORE_APPLY`, `TIMEOUT_BEFORE_APPLY_THEN_SUCCEED`, `FAIL_CLEANLY`) |
| `GET /api/workflows/{id}` | Queries live `ApprovalState`, plan description, external `TargetRecord` ground truth, and observed transition trace |
| `POST /api/workflows/{id}/approve` | Sends `humanApprove(reviewer, version)` signal (`400` on invalid JSON/enum) |
| `POST /api/workflows/{id}/reject` | Sends `humanReject(reviewer, version)` signal |
| `POST /api/workflows/{id}/amend` | Sends `agentAmendPlan(description)` signal (bumps version, clears prior approvals) |
| `POST /api/workflows/{id}/abort` | Sends `operatorAbort()` signal |
| `POST /api/workflows/{id}/verify` | Runs in-memory `TraceConformanceVerifier.verify(...)` in `< 1ms`, returning `{ valid, validatedSteps, distinctStates, totalTransitions, graphFingerprint, symmetryReducedStates, verificationMs, message, mermaidDiagram }` |
