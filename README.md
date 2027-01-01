# `verity4j`

**Native Java 21+ formal verification and choice-tape property testing for stateful and concurrent workflows: one pure Java class is both the formally verified specification and the production transition logic.**

- **Status:** Pre-release (`0.9.0-SNAPSHOT`)
- **Runtime Requirement:** JDK 21+ (Java 21+)
- **License:** [Apache-2.0](LICENSE) (Apache License 2.0)
- **Deep Dive:** [Why `verity4j`: Architecture, Trade-offs & Design Decisions](docs/why-verity4j.md)

`verity4j` eliminates the two-language spec-to-code drift problem by combining **TLA+/TLC-grade explicit-state model checking and LTL liveness** with **explicit typed effects, static bytecode purity, and shrinkable choice-tape property testing** (inspired by **Hypothesis/Conjecture** and **Blood**) directly inside standard Java and JUnit 5.

The verification core (`verity4j-core`) is **100% framework-agnostic** (zero `io.temporal.*` dependency) and verifies any stateful Java workflow (Temporal, Spring Boot, Kafka, Restate, or custom engines), paired with clean production/test Temporal modules (`verity4j-temporal` and `verity4j-temporal-testing`) and runnable showcases (`verity4j-examples`).

![verity4j: One Pure Java Spec Across Three Stages](docs/images/verity4j-three-stage-lifecycle.png)

---

## Quick Start

Requires **JDK 21+**. Run the full multi-module verification, purity, mutation-gate, and conformance suite from the repository root:

```bash
./gradlew test
```

Run the scaling benchmarks (`1,000`, `10,000`, and `50,000` reachable states, single-worker vs. 4-worker parallel BFS):

```bash
./gradlew benchmark
```

Launch the interactive local web UI (`DemoApp` on `http://127.0.0.1:8080`, backed by an embedded real-time Temporal engine and live `< 1 ms` `StateGraph` conformance telemetry):

```bash
./gradlew :verity4j-examples:run
```

Optional custom port or external Temporal server (`temporal server start-dev`):

```bash
./gradlew :verity4j-examples:run --args="--port 8081"
./gradlew :verity4j-examples:run --args="--temporal-address 127.0.0.1:7233"
```

---

## Four-Library Module Architecture (`0.9.0-SNAPSHOT`)

`verity4j` separates zero-dependency production primitives from test-only verification engines so your deployed service never ships model-checking or testing libraries:

| Module | Recommended Gradle Scope | Purpose & Key Public Types |
| :--- | :--- | :--- |
| **`verity4j-api`** | `implementation` | **Zero-dependency** production contract: spec annotations (`io.verity4j.core.annotation.*`), typed effect and failure primitives (`io.verity4j.core.effect.Effect`, `io.verity4j.core.effect.StepResult`, `io.verity4j.core.effect.EffectDispatcher`, `io.verity4j.core.effect.Outcome`, `io.verity4j.core.effect.ObservedStep`). |
| **`verity4j-core`** | `testImplementation` | Framework-agnostic verification engine (zero `io.temporal.*` dependency): `io.verity4j.core.engine.JavaModelChecker`, `io.verity4j.core.engine.TraceConformanceVerifier`, `io.verity4j.core.property.PropertyExplorer`, `io.verity4j.core.property.ChoiceTape`, and `io.verity4j.core.purity.PurityRules` (powered internally by ArchUnit with no ArchUnit API leak to consumers). |
| **`verity4j-temporal`** | `implementation` | Clean Temporal runtime bridge (`io.verity4j.temporal.ObservedTransition`, `io.verity4j.temporal.TemporalEffectRunner`) with zero `temporal-testing` or ArchUnit on the production classpath. |
| **`verity4j-temporal-testing`** | `testImplementation` | Test-only Temporal conformance and purity toolkit: `io.verity4j.temporal.testing.TemporalConformanceRunner`, `io.verity4j.temporal.testing.TemporalConformanceDriver`, `io.verity4j.temporal.testing.ReplayOutcome`, and `io.verity4j.temporal.testing.TemporalPurityRules`. |

```groovy
dependencies {
    // Production classpath: zero-dependency spec API (+ Temporal runtime bridge if using Temporal)
    implementation 'io.verity4j:verity4j-api:0.9.0-SNAPSHOT'
    implementation 'io.verity4j:verity4j-temporal:0.9.0-SNAPSHOT'

    // Test classpath only: model checker, property explorer, purity rules, conformance runner
    testImplementation 'io.verity4j:verity4j-core:0.9.0-SNAPSHOT'
    testImplementation 'io.verity4j:verity4j-temporal-testing:0.9.0-SNAPSHOT'
}
```

---

## Core Capabilities

### 1. Exhaustive Model Checking & LTL Liveness (`verity4j-core`)
- **Single-Source Executable Specs:** Write one pure Java class (`@VerifiedWorkflow`) using immutable Java `record` states, `@InitialState` (single `S` or multi-root `Set<S>` / `List<S>` / `Stream<S>`), and `@Action` methods with finite domains inferred from `Enum`, `boolean`, `@Range`, and `@Domain`.
- **Safety, Monotonicity & Idempotence:** Exhaustive BFS (serial or deterministic level-synchronous parallel `workers(n)`) verifies `@Invariant`, `@StepInvariant` (`[][A]_v`), `@Absorbing` terminal states, and structural `@Action(idempotent = true)` across every reachable state.
- **Weak & Strong Fairness + Full LTL Over Fair SCCs:** `LivenessChecker` implements iterative Tarjan SCC decomposition with Emerson-Lei recursive elimination supporting `Fairness.WEAK` (`@Action(fairness = Fairness.WEAK)`), `Fairness.STRONG` (`@Action(fairness = Fairness.STRONG)`), grouped fairness (`fairGroup`), deadlock detection, `@Eventually` (`<>Q`), `@LeadsTo` (`P ~> Q`), `@AlwaysEventually` (`[]<>P`), and `@EventuallyAlways` (`<>[]P`) with guaranteed-fair minimal lasso counterexamples.
- **Partitioned Symmetry Reduction & Effect-Aware Spec Fingerprinting:** `@Symmetric(group = "...")` collapses mirror-image actor permutations (switching to a symmetry-invariant heuristic beyond `7!`), and `io.verity4j.core.engine.StateGraph` computes a deterministic cross-JVM 64-character SHA-256 behavioral digest covering initial states, reachable states, transitions, fairness modes, and emitted `Effect`s.

### 2. Explicit Typed Effects, Purity & Choice-Tape Property Testing (`verity4j-api` + `verity4j-core`)
- **Typed Effects & Dead-Effect Auditing:** Side effects are returned as typed `sealed interface` ADTs via `StepResult<S, E>`, dispatched exhaustively via `EffectDispatcher<E, R>`, and audited by `DeadEffectAuditor` to flag unreachable effect subtypes.
- **Oracle-Free Sealed Failure Algebra (`Outcome<T, E>`):** Explicit `Succeeded | CleanFailure | AmbiguousTimeout(detail) | TransientFailure` domain boundary enforced by exhaustive Java 21+ pattern-matching `switch`.
- **Framework-Agnostic Static Purity (`PurityRules` + `TemporalPurityRules`):** `PurityRules.forPackage(...).forbidPackages(...).allowAdditionalValueTypes(...).check()` scans compiled bytecode to reject hidden I/O, networking, clocks, randomness, atomics, `ProcessBuilder`/`Runtime`/`ThreadLocal`, and mutable state without coupling `verity4j-core` to Temporal.
- **Tier-2 Stateful Property Exploration (`ChoiceTape` + `PropertyExplorer`):** Explores unbounded `@Arbitrary` domains (`BigDecimal`, `String`, `int`, `long`, `boolean`, `Enum`, `LocalDate`, `Instant`, plus custom `ArbitraryGenerator<T>` via `PropertyOptions.withGenerator(...)`) with automatic delta-debugging counterexample shrinking, opt-in `PropertyOptions.withRandomSeed()`, and compact, deterministic `v4j1_<base64url>` replay tokens (`PropertyExplorer.replay`).

### 3. Temporal Runtime Conformance (`verity4j-temporal` + `verity4j-temporal-testing`)
- **Automatic `@Goal` Conformance Replay:** `JavaModelChecker` synthesizes shortest-path `@Goal` traces in memory; `TemporalConformanceRunner` replays every goal in isolated Temporal `TestWorkflowEnvironment` instances.
- **Exhaustive Effect Execution:** `TemporalEffectRunner` dispatches every emitted `StepResult.effects()` entry in FIFO order through an exhaustive `EffectDispatcher`.
- **Sub-Millisecond Live Conformance:** `TraceConformanceVerifier` validates real execution traces against the verified `StateGraph` in under `1.0 ms`.

---

## Real Verifier Failure Outputs

### 1. Guaranteed-Fair Liveness Lasso (`WeakFairLockSpec`)

Running `JavaModelChecker.verify(new WeakFairLockSpec()).assertPassed()` catches Actor A starvation when `acquireA` uses `@Action(fairness = Fairness.WEAK)` instead of `Fairness.STRONG`, printing a guaranteed-fair lasso counterexample:

```text
Verification FAILED for workflow 'WeakFairLock': 1 violation(s) found (8 distinct states, 14 transitions, 64 ms)

--- Violation #1 [ALWAYS_EVENTUALLY] Actor A enters critical section infinitely often (starves under Weak Fairness) ---
Inescapable fair SCC of size 3 in !P anchored at LockState[holder=ACTOR_B, aWaiting=true, bWaiting=false] violates @AlwaysEventually(Actor A enters critical section infinitely often (starves under Weak Fairness))
Counterexample prefix:
Initial: LockState[holder=ACTOR_B, aWaiting=false, bWaiting=false]
  [1] requestA() -> LockState[holder=ACTOR_B, aWaiting=true, bWaiting=false]  // Actor A requests lock
Cycle:
  (loop 1) releaseB() -> LockState[holder=NONE, aWaiting=true, bWaiting=false]  // Actor B releases lock
  (loop 2) requestB() -> LockState[holder=NONE, aWaiting=true, bWaiting=true]  // Actor B requests lock
  (loop 3) acquireB() -> LockState[holder=ACTOR_B, aWaiting=true, bWaiting=false]  // Actor B acquires lock
```

### 2. Shrunk Choice-Tape Counterexample & Deterministic Replay Token (`LedgerRefundBuggySpec`)

Running `PropertyExplorer.explore(new LedgerRefundBuggySpec(), PropertyOptions.defaults()).assertPassed()` catches a cumulative over-refund bug over unbounded `@Arbitrary BigDecimal` amounts, shrinks the failing 10-step trace down to 3 minimal steps, and emits a portable replay token:

```text
Property exploration FAILED for workflow 'LedgerRefundBuggy' (trials=1, totalSteps=10, seed=42, elapsed=31 ms)
Violation [INVARIANT] Conservation of funds: totalRefunded never exceeds totalCharged and balances are non-negative: Invariant 'Conservation of funds: totalRefunded never exceeds totalCharged and balances are non-negative' failed on state LedgerState[totalCharged=700.07, totalRefunded=700.08, chargeCount=1, refundCount=2]
Counterexample (shrunkSteps=3, originalSteps=10):
Initial: LedgerState[totalCharged=0.00, totalRefunded=0.00, chargeCount=0, refundCount=0]
  [1] recordCharge(700.07) -> LedgerState[totalCharged=700.07, totalRefunded=0.00, chargeCount=1, refundCount=0]  // Recorded charge 700.07
  [2] issueRefund(1.00) -> LedgerState[totalCharged=700.07, totalRefunded=1.00, chargeCount=1, refundCount=1]  // Issued refund 1.00
  [3] issueRefund(699.08) -> LedgerState[totalCharged=700.07, totalRefunded=700.08, chargeCount=1, refundCount=2]  // Issued refund 699.08
Replay token: v4j1_BgKTogQBAAGwoQQ
```

Replaying `PropertyExplorer.replay(new LedgerRefundBuggySpec(), "v4j1_BgKTogQBAAGwoQQ")` reproduces this exact 3-step `INVARIANT` failure deterministically on any JVM without relying on RNG seed state.

---

## Ecosystem Comparison

| Tool / Framework | Primary Verification Target | Spec = Production Code? | Exhaustive State & LTL Fairness? | Unbounded Property Shrinking? | Static Purity / Runtime Conformance? |
| :--- | :--- | :--- | :--- | :--- | :--- |
| **`verity4j`** | Stateful & concurrent Java workflow state machines | **Yes** (one pure Java 21+ class) | **Yes** (BFS, WF/SF, LTL lassos, symmetry) | **Yes** (`ChoiceTape` + `v4j1_` tokens) | **Yes** (`PurityRules` + `<1 ms` `TraceConformanceVerifier`) |
| **TLA+ / TLC** | High-level distributed protocol designs | No (separate `.tla` DSL; manual translation) | **Yes** (industry gold standard) | No | No (design-time only) |
| **jqwik** | General Java property-based unit tests | Tests production code directly | No (no state-graph BFS or LTL fairness) | **Yes** (type-based shrinkers) | No |
| **ArchUnit** | Bytecode architecture & dependency rules | Analyzes compiled JVM classes | No | No | Static architecture rules only (used internally by `verity4j-core`) |
| **Java Pathfinder (JPF)** | Low-level JVM bytecode interleavings | Runs bytecode on custom JVM | **Yes** (JVM thread schedules; heavy overhead) | No | No (custom JVM, not JUnit 5 library) |
| **Lincheck** | Concurrent lock-free JVM data structures | Tests Java classes directly | Bounded linearizability schedules | Minimal interleaving traces | Data-structure linearizability (no workflow LTL/effects) |
| **Temporal / Spring State Machine** | Durable workflow execution / runtime FSM orchestration | Runtime execution engine only | No (does not prove invariants or fairness) | No | Infrastructure durability/routing (complementary to `verity4j`) |

---

## Measured Scaling Benchmarks (`./gradlew benchmark`)

Captured from `./gradlew benchmark` (multi-actor finite workflow benchmarks comparing single-worker `W1` vs. deterministic level-synchronous 4-worker `W4` BFS, verifying identical `StateGraph` fingerprints across worker counts):

| States | Transitions | W1 Time | W1 Throughput | W4 Time | W4 Throughput | Speedup | Heap Delta MB (W1 / W4) |
| ---: | ---: | ---: | ---: | ---: | ---: | ---: | ---: |
| 1,000 | 3,385 | 12.89 ms | 77,564 states/s (262,555 tr/s) | 11.73 ms | 85,271 states/s (288,644 tr/s) | 1.10x | 4.78 / 7.09 |
| 10,000 | 34,600 | 101.09 ms | 98,923 states/s (342,275 tr/s) | 55.11 ms | 181,451 states/s (627,820 tr/s) | 1.83x | 0.00 / 0.00 |
| 50,000 | 174,050 | 375.46 ms | 133,171 states/s (463,568 tr/s) | 349.19 ms | 143,190 states/s (498,443 tr/s) | 1.08x | 28.07 / 52.57 |

---

## Repository Layout

```text
verity4j/
├── verity4j-api/               # Zero-dependency annotations & typed effect/outcome primitives (production scope)
├── verity4j-core/              # Model checker, LTL fairness, ChoiceTape property explorer & ArchUnit PurityRules (test scope, ZERO io.temporal.*)
├── verity4j-temporal/          # Clean Temporal runtime bridge: ObservedTransition & TemporalEffectRunner (production scope)
├── verity4j-temporal-testing/  # TemporalConformanceRunner, TemporalConformanceDriver, ReplayOutcome & TemporalPurityRules (test scope)
└── verity4j-examples/          # Reference showcases & interactive DemoApp web UI
    ├── src/main/java/com/example/verified/
    │   ├── spec/               # Pure workflow spec: AgentActionSpec, ApprovalState, ApprovalEffect, Reviewer (@Symmetric), WorkflowPhase
    │   ├── lock/               # Multi-initial-state Strong Fairness showcase: FairLockSpec
    │   ├── ledger/             # Unbounded BigDecimal property-testing showcase: LedgerRefundSpec
    │   ├── temporal/           # Thin oracle-free Temporal shell: AgentActionWorkflowImpl, SimulatedToolActivitiesImpl
    │   └── app/DemoApp.java    # Interactive local HTTP dashboard + live <1ms conformance & symmetry telemetry
    └── src/test/java/com/example/verified/
        ├── spec/               # Verification-only closed-world composition: AgentActionSystemSpec, WorldState, ExternalState
        ├── temporal/           # Verification-only test driver: AgentActionConformanceDriver
        ├── testspecs/          # Intentional buggy specs: WeakFairLockSpec, LedgerRefundBuggySpec, AgentActionSpecBuggy
        └── *Test.java          # Verification, purity, mutation-gate, hygiene, conformance & documentation integrity tests
```

---

## Reference Showcases (`verity4j-examples`)

1. **AI Agent High-Risk Action Approval (`com.example.verified.spec` + `.temporal`):**
   - Models 2-of-N distinct human quorum (`ALICE`, `BOB` marked `@Symmetric(group = "primary")`; `SEC_ONCALL` non-symmetric escalation-only), idempotent approvals, plan revision (`version 1 -> 2` clearing stale approvals), two-stage fair SLA timers (`PendingReview -> Escalated -> Expired`), oracle-free single-probe ambiguous tool timeout reconciliation, and safe mid-flight `OperatorAbort` (`@LeadsTo(from = "abortPending", to = "abortSettled")`).
   - Cleanly separates the production pure workflow spec (`AgentActionSpec` in `src/main/java`: **146 distinct states**, `< 146` with symmetry reduction, `0` dead effects) from the test-only closed-world composition (`AgentActionSystemSpec` + `WorldState` + `ExternalState` in `src/test/java`: **170 distinct states**, proving `noDoubleExecution` and belief-to-truth convergence and synthesizing all **11 `@Goal` traces** replayed via `AgentActionConformanceDriver` inside Temporal's `TestWorkflowEnvironment` + `WorkflowReplayer`).
2. **Strong vs. Weak Fairness Lock Contention (`com.example.verified.lock`):**
   - `FairLockSpec` (`src/main/java`) vs. `WeakFairLockSpec` (`src/test/java`) proves a multi-initial-state lock-contention model fails `@AlwaysEventually` (`[]<>P`) with a guaranteed-fair starvation lasso under `Fairness.WEAK` and passes cleanly under `Fairness.STRONG`.
3. **Unbounded `BigDecimal` Ledger Conservation (`com.example.verified.ledger`):**
   - `LedgerRefundSpec` (`src/main/java`) vs. `LedgerRefundBuggySpec` (`src/test/java`) verifies conservation of funds over `@Arbitrary BigDecimal` amounts with `PropertyExplorer`, automatically shrinking cumulative over-refund bugs via `ChoiceTape` and replaying them deterministically via `v4j1_` tokens.

### Local Web UI REST Endpoints (`DemoApp`)

| Method & Path | Description |
| :--- | :--- |
| `GET /` | Serves the zero-dependency single-page dashboard (`web/index.html`) |
| `GET /api/workflows` | Lists tracked workflows and verified `StateGraph` telemetry (`distinctStates`, `totalTransitions`, `graphFingerprint`, `symmetryReducedStates`) |
| `POST /api/workflows` | Starts an `AgentActionWorkflow` with selectable fault injection (`NORMAL`, `TIMEOUT_AFTER_APPLY`, `TIMEOUT_BEFORE_APPLY`, `TIMEOUT_BEFORE_APPLY_THEN_SUCCEED`, `FAIL_CLEANLY`) |
| `GET /api/workflows/{id}` | Queries live `ApprovalState`, plan description, external `TargetRecord` ground truth, and observed transition trace |
| `POST /api/workflows/{id}/approve` | Sends `humanApprove(reviewer, version)` signal (`400` on invalid JSON/enum) |
| `POST /api/workflows/{id}/reject` | Sends `humanReject(reviewer, version)` signal |
| `POST /api/workflows/{id}/amend` | Sends `agentAmendPlan(description)` signal (bumps version, clears prior approvals) |
| `POST /api/workflows/{id}/abort` | Sends `operatorAbort()` signal |
| `POST /api/workflows/{id}/verify` | Runs in-memory `TraceConformanceVerifier.verify(...)` in `< 1 ms`, returning `{ valid, validatedSteps, distinctStates, totalTransitions, graphFingerprint, symmetryReducedStates, verificationMs, message, mermaidDiagram }` |
