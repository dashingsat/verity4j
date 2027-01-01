# `verity4j`

**Native Java 21+ formal verification, LTL fairness, static purity, and choice-tape property testing: one pure Java class is both the formally verified specification and the production transition logic.**

* **Status:** Pre-release (`0.9.0-SNAPSHOT`) | **Runtime:** JDK 21+ | **License:** [Apache-2.0](LICENSE) | **Contributing:** [CONTRIBUTING.md](CONTRIBUTING.md) | **Security:** [SECURITY.md](SECURITY.md)

**Jump to:** [Quick Start](#quick-start) | [1. The Verification Gap](#1-the-verification-gap-in-modern-stateful-java-systems) | [2. Why Now and Packaging](#2-why-now-bringing-formal-verification-typed-effects-and-choice-tapes-to-java) | [3. Plain Java Syntax](#3-developer-experience-and-capabilities-plain-java-syntax-and-gradlew-test) | [Annotations Reference](#37-quick-reference-verity4j-annotations-and-when-they-run) | [4. Under the Hood](#4-under-the-hood-conceptual-architecture-and-design-decisions) | [5. Comparison](#5-ecosystem-comparison) | [6. Benchmarks and Showcases](#6-measured-scaling-performance-and-concrete-proof-points) | [7. Honest Boundaries](#7-honest-boundaries-and-what-comes-next)

![verity4j: One Pure Java Spec Across Three Stages](docs/images/verity4j-three-stage-lifecycle.png)

## Quick Start

Requires **JDK 21+**. Clone and run the full multi-module verification, purity, mutation-gate, and conformance suite (299 tests across 5 modules):

```bash
./gradlew test
```

Run the scaling benchmarks (`1,000`, `10,000`, and `50,000` reachable states) or launch the interactive local dashboard (`http://127.0.0.1:8080`, backed by an embedded real-time Temporal engine and live `< 1 ms` conformance telemetry):

```bash
./gradlew benchmark
./gradlew :verity4j-examples:run
```

Publish locally with `./gradlew publishToMavenLocal` (artifacts are not yet on Maven Central while in `0.9.0-SNAPSHOT`) and wire `verity4j` with strict production vs. test separation:

```groovy
repositories {
    mavenLocal()
    mavenCentral()
}

dependencies {
    // Production classpath: zero-dependency spec API
    implementation 'io.verity4j:verity4j-api:0.9.0-SNAPSHOT'
    // Optional: Temporal runtime bridge (only if using Temporal)
    implementation 'io.verity4j:verity4j-temporal:0.9.0-SNAPSHOT'

    // Test classpath only: model checker, property explorer, purity rules, conformance runner
    testImplementation 'io.verity4j:verity4j-core:0.9.0-SNAPSHOT'
    // Optional: Temporal conformance runner and purity rules (only if using Temporal)
    testImplementation 'io.verity4j:verity4j-temporal-testing:0.9.0-SNAPSHOT'
}
```

## 1. The Verification Gap in Modern Stateful Java Systems

Most painful outages in stateful backend services do not come from broken string parsing or off-by-one loops. They happen in the seams between states, signals, retries, timers, and partial failures.

Consider any non-trivial Java service running in production today: a payment ledger, a distributed lock coordinator, an order fulfillment engine, or an AI agent executing high-risk actions behind human approvals. Four structural gaps repeatedly cause production bugs:

1. **Unit tests only verify the paths you already thought of.**
   Example-based tests check happy paths and whichever edge cases an engineer remembers to script. They rarely explore every interleaving of duplicate deliveries, out-of-order signals, plan revisions arriving mid-review, ambiguous remote timeouts (where the downstream system may or may not have applied the mutation), mid-flight cancellations, SLA timer races, or starvation under lock contention.
2. **Infrastructure resilience does not prove business correctness.**
   Durable execution platforms and message brokers guarantee that your code recovers after crashes and retries transport errors. None of them can prove that your *business state machine* never executes a side effect twice, never drops an in-flight abort, never over-refunds a ledger across cumulative partial refunds, or always terminates without deadlocking.
3. **Traditional formal methods suffer from two-language drift.**
   Tools like TLA+ and TLC are proven at catching deep concurrency bugs before production. Yet writing a separate `.tla` model and hand-translating it into Java creates an immediate drift problem. Six months later, the Java service has shipped dozens of pull requests while the formal model sits untouched as stale documentation.
4. **Pure business logic quietly rots in mainstream languages.**
   Even when a team isolates state transitions into a "pure" Java class, nothing stops a future change from introducing `Instant.now()`, `UUID.randomUUID()`, `System.getenv()`, a hidden network call, or a `private final AtomicInteger` field. Once hidden side effects or mutable state leak in, deterministic replay and formal reasoning break down.

## 2. Why Now: Bringing Formal Verification, Typed Effects, and Choice Tapes to Java

Three proven verification ideas have converged in recent years:

* **Explicit-state model checking and LTL fairness (TLA+/TLC):** Systematically exploring every reachable state and strongly connected component to prove invariants, termination, and absence of starvation.
* **Choice-sequence property testing and integrated shrinking (Hypothesis / Conjecture and Blood):** Pioneered by **Hypothesis** and its **Conjecture** choice-sequence engine and popularized as a language-level primitive (`std.Tape`) by **Blood** (the systems language from Anomaly / OpenCode), choice tapes record every random decision as a flat sequence of integers so shrinking becomes completely generic and failures replay deterministically without custom shrinkers.
* **Explicit typed effects and failure profiles (Blood):** Side effects and failure modes are explicit in signatures rather than hidden inside ambient globals.

As AI agents and long-running stateful services take on higher-stakes autonomous operations, hand-written unit tests are no longer a sufficient safety net. Yet most engineering organizations run on Java 21+, JVM observability, JUnit 5, and Gradle or Maven pipelines, where rewriting mission-critical services into a brand-new systems language is rarely realistic.

**`verity4j`** brings all three ideas into standard Java today. It pairs TLA+/TLC-grade exhaustive model checking and liveness verification with explicit typed effects, static bytecode purity, and Hypothesis/Conjecture- and Blood-inspired choice-tape property testing directly inside JUnit 5, with zero custom compiler, zero external DSL, and zero JVM rewrite. One pure Java class serves as both the formally verified specification and the production transition logic.

### Clean Four-Library Packaging (`0.9.0-SNAPSHOT`)

To keep production classpaths minimal, `verity4j` is split into four published library modules (with zero JPMS split packages and explicit `Automatic-Module-Name` headers):

| Module | Gradle Scope | Purpose and Key Public Types |
| :--- | :--- | :--- |
| **`verity4j-api`** | `implementation` | **Zero-dependency** production contract: spec annotations (`io.verity4j.core.annotation.*`) and typed effect/outcome primitives (`io.verity4j.core.effect.Effect`, `io.verity4j.core.effect.StepResult`, `io.verity4j.core.effect.EffectDispatcher`, `io.verity4j.core.effect.Outcome`, `io.verity4j.core.effect.ObservedStep`). |
| **`verity4j-core`** | `testImplementation` | Framework-agnostic verification engine (zero `io.temporal.*` dependency): `io.verity4j.core.engine.JavaModelChecker`, `io.verity4j.core.engine.TraceConformanceVerifier`, `io.verity4j.core.property.PropertyExplorer`, `io.verity4j.core.property.ChoiceTape`, and `io.verity4j.core.purity.PurityRules` (powered internally by ArchUnit without leaking ArchUnit onto consumer compile classpaths). |
| **`verity4j-temporal`** | `implementation` | Thin Temporal runtime bridge (`io.verity4j.temporal.ObservedTransition`, `io.verity4j.temporal.TemporalEffectRunner`) with zero `temporal-testing` or ArchUnit on the production classpath. |
| **`verity4j-temporal-testing`** | `testImplementation` | Test-scoped Temporal conformance and purity toolkit (`io.verity4j.temporal.testing.TemporalConformanceRunner`, `io.verity4j.temporal.testing.TemporalConformanceDriver`, `io.verity4j.temporal.testing.ReplayOutcome`, and `io.verity4j.temporal.testing.TemporalPurityRules`). |

## 3. Developer Experience and Capabilities: Plain Java Syntax and `./gradlew test`

Formal verification only gets adopted when an everyday Java developer can use it without learning a new language or toolchain.

**The core mental model:** You split a stateful workflow into two pieces: a **pure state-machine class** (`(State, Event) -> (NextState, Effects)`) and a **thin runtime shell** that executes the returned effects (HTTP calls, database writes, timers) and feeds each outcome back as the next action. `verity4j` formally verifies that pure Java class directly, and your production service runs the exact same class, eliminating spec-to-code drift.

Everything in your domain model uses plain standard Java 21+ (`record`, `enum`, `sealed interface`, and pattern-matching `switch`). All specification annotations come from `io.verity4j.core.annotation.*`, and effect/transition types come from `io.verity4j.core.effect.*` in the zero-dependency `verity4j-api` module, with zero Spring, Jakarta Validation, or Temporal annotations required.

**What runs across the three stages:** Because Java has no custom verification compiler, `verity4j`'s annotations are passive runtime metadata (`@Retention(RetentionPolicy.RUNTIME)`) that add zero proxy or reflection overhead in production. Responsibilities split cleanly across three stages (illustrated in the diagram at the top):

* **At `javac` compile time:** Standard Java type checking and exhaustive pattern-matching `switch` over your sealed `Effect` and `Outcome` types.
* **During `./gradlew test` (JUnit 5):** Standard JUnit 5 `@Test` methods invoke `JavaModelChecker.verify(...)` (Sections 3.1 to 3.4), `PropertyExplorer.explore(...)` (Section 3.5), and `PurityRules...check()` (Section 3.6). Those calls inspect the annotations, explore the state space, check every safety, liveness, idempotence, and purity rule, and fail the build on any violation.
* **In production runtime:** Your thin runtime shell calls the plain Java methods on your spec class directly (and can optionally validate recorded live transitions with `TraceConformanceVerifier`).

Below is how each capability in `verity4j` maps from a real-world engineering scenario to plain Java syntax and `./gradlew test`.

### 3.1 State, Actions, and Finite Domains

**The scenario:** You are building an approval flow where an AI agent proposes a risky production database migration. Two distinct primary reviewers (`ALICE` and `BOB`) must approve the current plan version before execution begins, while an on-call security engineer (`SEC_ONCALL`) can only approve after an escalation timer fires. You want the verifier to explore every valid reviewer and plan version automatically, without wasting work exploring interchangeable permutations of `ALICE` and `BOB`.

**How you write it:** Model your domain in plain Java (an immutable `record` for state, an `enum` for actors, and a `sealed interface` extending `verity4j`'s `Effect` for side effects), then annotate the spec with five annotations from `io.verity4j.core.annotation.*`:

* `@VerifiedWorkflow` marks the pure specification class.
* `@InitialState` declares the starting state (or multiple starting states).
* `@Action` marks each state transition method, returning a `StepResult` with the next state and any typed effects for your runtime shell to execute (never running I/O directly).
* `@Range` (or `@Domain` for discrete value sets) bounds finite input parameters, while `Enum` and `boolean` domains are inferred automatically.
* `@Symmetric` marks interchangeable actors so the verifier collapses mirror-image permutations instead of checking `ALICE`-then-`BOB` and `BOB`-then-`ALICE` separately.

```java
import io.verity4j.core.annotation.*; // From zero-dependency verity4j-api
import io.verity4j.core.effect.*;     // Effect and StepResult

// Plain Java enum with symmetry tags on interchangeable actors
public enum Reviewer {
    @Symmetric(group = "primary") ALICE, // Interchangeable with BOB
    @Symmetric(group = "primary") BOB,
    SEC_ONCALL; // Non-symmetric: eligible only after escalation
}

// Plain Java sealed interface extending verity4j's marker Effect interface
public sealed interface ApprovalEffect extends Effect
        permits ApprovalEffect.ExecuteTool,
                ApprovalEffect.ProbeToolStatus,
                ApprovalEffect.CompensateTool {
    record ExecuteTool(int version, int attempt) implements ApprovalEffect {}
    record ProbeToolStatus(int version) implements ApprovalEffect {}
    record CompensateTool(int version) implements ApprovalEffect {}
}

// Plain Java record: immutable workflow state
public record ApprovalState(
        WorkflowPhase phase,
        int version,
        Set<Reviewer> approvals,
        boolean abortRequested,
        int executedVersion,
        int attempts) {
    public ApprovalState {
        approvals = approvals == null ? Set.of() : Set.copyOf(approvals);
    }
}

@VerifiedWorkflow(name = "AgentActionApproval")
public final class AgentActionSpec {

    @InitialState // Single S, Set<S>, List<S>, or Stream<S> supported
    public ApprovalState initialState() {
        return ApprovalState.initial();
    }

    @Action
    public StepResult<ApprovalState, ApprovalEffect> humanApprove(
            ApprovalState s,
            Reviewer reviewer,                              // Enum domain inferred automatically
            @Range(min = 1, max = 2) int planVersion) {     // Finite int domain {1, 2}
        if (!s.phase().isReviewPhase() || planVersion != s.version()
                || !reviewer.isEligible(s.phase()) || s.approvals().contains(reviewer)) {
            return StepResult.noOp(s, "ignored");
        }
        Set<Reviewer> updated = new HashSet<>(s.approvals());
        updated.add(reviewer);
        Set<Reviewer> nextApprovals = Set.copyOf(updated);

        if (nextApprovals.size() >= 2) {
            ApprovalState next = new ApprovalState(
                    WorkflowPhase.Executing, s.version(), nextApprovals, s.abortRequested(), 0, 1);
            return StepResult.of(next, new ApprovalEffect.ExecuteTool(s.version(), 1), "quorum reached");
        }
        return StepResult.of(
                new ApprovalState(s.phase(), s.version(), nextApprovals, s.abortRequested(), 0, 0),
                "approval recorded");
    }
}
```

**What happens during `./gradlew test`:** When your JUnit 5 test runs `JavaModelChecker.verify(new AgentActionSpec()).assertPassed()`, `verity4j` deterministically explores every reachable combination of reviewers, plan versions, and phases, while `@Symmetric(group = "primary")` collapses mirror-image `ALICE`/`BOB` states without blurring `SEC_ONCALL`'s distinct privileges.

### 3.2 Safety, Monotonicity, and Idempotence

**The scenario:** Three classic bugs slip into stateful services all the time: (1) a bug lets an execution finish as `Completed` even though an operator hit abort mid-flight, (2) a stray update rolls a plan version backward or mutates an already-finished workflow on a late signal, or (3) a retried HTTP call or duplicate queue delivery gets counted twice as two separate approvals.

**How you write it:** Declare safety, monotonicity, and idempotence rules right on the same spec class: `@Invariant` (must hold on every reachable state), `@StepInvariant` (must hold across every `(prev, next)` transition), `@Absorbing` (terminal states must never mutate), and `@Action(idempotent = true)` (marks actions that must leave state unchanged when applied twice in a row with the same inputs):

```java
// Inside AgentActionSpec (annotations from io.verity4j.core.annotation.*):

@Action(idempotent = true) // Re-invoked twice with identical args to prove idempotence
public StepResult<ApprovalState, ApprovalEffect> humanApprove(
        ApprovalState s, Reviewer reviewer, @Range(min = 1, max = 2) int planVersion) {
    // ... same transition body as Section 3.1
}

@Invariant("Completed state cannot have abortRequested=true")
public boolean abortRespected(ApprovalState s) {
    return !(s.phase() == WorkflowPhase.Completed && s.abortRequested());
}

@StepInvariant("Plan version never decreases")
public boolean versionNeverDecreases(ApprovalState prev, ApprovalState next) {
    return next.version() >= prev.version();
}

@Absorbing("Terminal states never mutate")
public boolean isTerminal(ApprovalState s) {
    return s.phase().isTerminal();
}
```

**What happens during `./gradlew test`:** `JavaModelChecker.verify(...)` checks every `@Invariant`, `@StepInvariant`, `@Absorbing`, and `@Action(idempotent = true)` rule across *every* reachable state and transition, re-invoking each idempotent action a second time with identical arguments, and fails the Gradle build with the shortest trace from the initial state to the failing step if any rule breaks.

### 3.3 Liveness, Deadlocks, and Fairness

**The scenario:** A state machine that freezes forever never violates a safety invariant, yet in production a stuck workflow or starved worker is a real outage. You need to prove two kinds of progress: in your approval flow, every run must eventually terminate and any mid-flight abort must eventually settle into `Aborted` or `RolledBack`; in a shared lock protocol with multiple initial states, Actor A must not starve forever just because Actor B keeps grabbing the lock first.

**How you write it:** Declare liveness and progress properties using `@Eventually` (reaches a target state on every fair path), `@LeadsTo` (whenever condition A holds, condition B eventually follows, referencing boolean methods labeled with `@StatePredicate`), `@AlwaysEventually` (keeps visiting a state infinitely often), and `@EventuallyAlways` (eventually settles into a condition and stays there). Specify scheduler fairness on `@Action` using `Fairness.WEAK` (if an action stays *continuously* enabled, it eventually runs) or `Fairness.STRONG` (if an action is enabled *repeatedly, even intermittently*, it eventually runs), optionally grouped via `fairGroup`. Whenever a liveness property fails, `verity4j` reports a **lasso** counterexample (a finite prefix path leading into an infinite fair cycle):

```java
@VerifiedWorkflow(name = "AgentActionApproval")
@LeadsTo(from = "abortPending", to = "abortSettled")
public final class AgentActionSpec {

    @Eventually("Workflow always reaches a valid terminal state")
    public boolean alwaysTerminates(ApprovalState s) {
        return s.phase().isTerminal();
    }

    @StatePredicate("abortPending")
    public boolean abortPending(ApprovalState s) {
        return s.abortRequested() && !s.phase().isTerminal();
    }

    @StatePredicate("abortSettled")
    public boolean abortSettled(ApprovalState s) {
        return s.phase() == WorkflowPhase.Aborted || s.phase() == WorkflowPhase.RolledBack;
    }
}
```

And for lock contention where Actor A and Actor B compete for a single lock: if Actor B repeatedly acquires and releases the lock, `holder` keeps toggling between `NONE` and `ACTOR_B`. Because `acquireA` is repeatedly disabled while Actor B holds the lock, it is never *continuously* enabled, so `Fairness.WEAK` allows Actor A to starve forever, whereas `Fairness.STRONG` guarantees Actor A eventually gets its turn. Notice also that `acquireA` returns `StepResult.disabled()` when its precondition fails rather than `StepResult.noOp(...)`: `noOp` models an *enabled* action that intentionally leaves state unchanged (such as an ignored duplicate signal in Section 3.1), while `disabled()` tells the verifier the action cannot fire in this state at all, which is essential for deadlock detection and fairness evaluation:

```java
@VerifiedWorkflow(name = "FairLock")
public final class FairLockSpec {

    @InitialState
    public Set<LockState> initialStates() {
        return Set.of(
                new LockState(LockHolder.NONE, false, false),
                new LockState(LockHolder.ACTOR_B, false, false));
    }

    // Fails @AlwaysEventually with a starvation lasso under Fairness.WEAK;
    // passes cleanly under Fairness.STRONG.
    @Action(fairness = Fairness.STRONG, fairGroup = "acquireA")
    public StepResult<LockState, Effect> acquireA(LockState s) {
        if (s.holder() != LockHolder.NONE || !s.aWaiting()) {
            return StepResult.disabled();
        }
        return StepResult.of(new LockState(LockHolder.ACTOR_A, false, s.bWaiting()), "A acquires lock");
    }

    @AlwaysEventually("Actor A enters critical section infinitely often")
    public boolean actorAEntersInfinitelyOften(LockState s) {
        return s.holder() == LockHolder.ACTOR_A;
    }
}
```

**Real captured failure output from `WeakFairLockSpec`:** Changing `acquireA` from `Fairness.STRONG` to `@Action(fairness = Fairness.WEAK, fairGroup = "acquireA")` causes `JavaModelChecker.verify(new WeakFairLockSpec()).assertPassed()` to fail immediately with this real guaranteed-fair starvation lasso:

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

### 3.4 Explicit Typed Effects and Exhaustive Failure Handling

**The scenario:** Your service calls a downstream tool and hits a network timeout. Did the remote database commit the change right before the socket dropped, or did the request never arrive? Blindly retrying risks double execution, while unused effect branches silently rot as dead code.

**How you write it:** In your thin runtime shell, translate emitted `StepResult` effects into real I/O through `io.verity4j.core.effect.EffectDispatcher` and represent external call results with `io.verity4j.core.effect.Outcome` (`Succeeded`, `CleanFailure`, `AmbiguousTimeout(detail)`, `TransientFailure`). This explicitly models ambiguous timeouts without assuming a hidden oracle that magically knows whether the remote call landed. Standard Java 21+ pattern-matching `switch` then makes handling every outcome mandatory at compile time before your shell feeds the next transition back into the spec:

```java
import io.verity4j.core.effect.Outcome;

void handleExecuteOutcome(Outcome<Void, String> outcome) {
    // Plain Java 21+ exhaustive switch over verity4j's sealed Outcome
    switch (outcome) {
        case Outcome.Succeeded<Void, String> ok ->
                applyStep("toolSucceeded", spec.toolSucceeded(state));
        case Outcome.CleanFailure<Void, String> fail ->
                applyStep("toolFailedCleanly", spec.toolFailedCleanly(state));
        case Outcome.AmbiguousTimeout<Void, String> timeout ->
                applyStep("toolTimedOut", spec.toolTimedOut(state));
        case Outcome.TransientFailure<Void, String> transientErr ->
                applyStep("toolTimedOut", spec.toolTimedOut(state));
    }
}
```

**What `javac` and `./gradlew test` prove:** First, at compile time, standard `javac` enforces exhaustive `switch` handling over every permitted `Effect` and `Outcome` subtype. Second, during `./gradlew test`, enabling `withCheckDeadEffects(true)` on `VerificationOptions` inside `JavaModelChecker.verify(...)` audits every permitted subtype of your sealed `Effect` hierarchy across the reachable state graph and fails the test if any effect is never emitted on any reachable transition.

### 3.5 Property Testing for Unbounded Data (Choice Tapes Inspired by Hypothesis/Conjecture and Blood)

**The scenario:** Now suppose you are verifying a payment ledger where charges and refunds can be *any* `BigDecimal` amount from `$1.00` to `$1,000.00`. You cannot enumerate every cent combination in a finite state graph. Yet a subtle bug (checking each individual refund against `totalCharged` instead of cumulative `totalRefunded + amount`) allows two valid-looking partial refunds to drain more money than was ever charged.

This choice-sequence shrinking paradigm was pioneered by **Hypothesis** and its **Conjecture** engine and adopted natively in **Blood**'s `verify` library (`std.Tape`): instead of forcing developers to write custom shrinkers for every domain type and command sequence, the runner records every random decision made during a trial (which initial state to start from, which action to invoke, which dollar amount to draw) as a flat sequence of non-negative integers. When a trial fails, shrinking becomes completely generic: the engine deletes chunks of irrelevant steps and pushes remaining integers toward zero, leaving a tiny integer sequence that can be replayed deterministically.

**How you write it in `verity4j`:** Annotate unbounded parameters with `@Arbitrary` on the exact same `@VerifiedWorkflow` class, then invoke `io.verity4j.core.property.PropertyExplorer` inside a standard JUnit 5 `@Test`. `PropertyExplorer` draws every action choice and `@Arbitrary` parameter from a `io.verity4j.core.property.ChoiceTape` automatically (supporting `BigDecimal`, `String`, `int`, `long`, `boolean`, `Enum`, `LocalDate`, `Instant`, and custom `ArbitraryGenerator<T>` registrations via `PropertyOptions.withGenerator(...)`):

```java
@VerifiedWorkflow(name = "LedgerRefund")
public final class LedgerRefundSpec {

    public record LedgerState(
            BigDecimal totalCharged, BigDecimal totalRefunded, int chargeCount, int refundCount) {}

    @InitialState
    public LedgerState initialState() {
        BigDecimal zero = BigDecimal.ZERO.setScale(2);
        return new LedgerState(zero, zero, 0, 0);
    }

    @Action
    public StepResult<LedgerState, Effect> recordCharge(
            LedgerState s,
            @Arbitrary(min = 100, max = 100_000, scale = 2) BigDecimal amount) {
        return StepResult.of(
                new LedgerState(s.totalCharged().add(amount), s.totalRefunded(),
                        s.chargeCount() + 1, s.refundCount()),
                "charge " + amount);
    }

    @Action
    public StepResult<LedgerState, Effect> issueRefund(
            LedgerState s,
            @Arbitrary(min = 100, max = 100_000, scale = 2) BigDecimal amount) {
        if (s.totalRefunded().add(amount).compareTo(s.totalCharged()) <= 0) {
            return StepResult.of(
                    new LedgerState(s.totalCharged(), s.totalRefunded().add(amount),
                            s.chargeCount(), s.refundCount() + 1),
                    "refund " + amount);
        }
        return StepResult.noOp(s, "insufficient refundable balance");
    }

    @Invariant("Total refunded never exceeds total charged")
    public boolean conservationOfFunds(LedgerState s) {
        return s.totalRefunded().compareTo(s.totalCharged()) <= 0;
    }

    @StepInvariant("Total charged never decreases")
    public boolean totalChargedMonotonic(LedgerState prev, LedgerState next) {
        return next.totalCharged().compareTo(prev.totalCharged()) >= 0;
    }
}
```

And in a standard JUnit 5 test class:

```java
import io.verity4j.core.property.*;
import org.junit.jupiter.api.Test;

@Test
void exploresUnboundedLedgerAndReplaysAnyFailureToken() {
    PropertyReport<LedgerState> report = PropertyExplorer.explore(
            new LedgerRefundSpec(),
            PropertyOptions.defaults().withTrials(500).withMaxStepsPerTrial(40));
    report.assertPassed();

    // If CI ever catches a bug, lock in its shrunk replay token as a permanent regression test
    // against your fixed spec (replaying against LedgerRefundBuggySpec reproduces the failure):
    // PropertyExplorer.replay(new LedgerRefundSpec(), "v4j1_BgKTogQBAAGwoQQ").assertPassed();
}
```

**Real captured failure output from `LedgerRefundBuggySpec`:** Running `PropertyExplorer.explore(new LedgerRefundBuggySpec(), PropertyOptions.defaults()).assertPassed()` catches the cumulative over-refund bug on trial 1 (`seed=42`), automatically shrinks the 10-step trace down to 3 minimal steps, and emits a live-replayable `v4j1_` token:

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

### 3.6 Static Purity, Behavioral Fingerprints, and Plain `./gradlew test`

**The scenario:** Six months after launch, a teammate accidentally introduces `Instant.now()`, an HTTP client, or a `private final List<String> cache = new ArrayList<>()` into the spec package, or silently changes which side effect a transition emits. You want a single `./gradlew test` run in IntelliJ or CI to tie all of Sections 3.1 to 3.4 together, catch purity drift in compiled bytecode, detect behavioral changes via a stable digest, and verify live production traces programmatically.

**How you write it:** Combine `io.verity4j.core.purity.PurityRules`, `io.verity4j.core.engine.JavaModelChecker`, `VerificationOptions`, `VerificationReport`, and `io.verity4j.core.engine.TraceConformanceVerifier` inside a standard JUnit 5 `@Test` method targeting your spec package (`com.acme.orders.spec`):

```java
import static org.assertj.core.api.Assertions.assertThat;

import com.acme.orders.spec.OrderApprovalSpec;
import com.acme.orders.spec.OrderState;
import io.verity4j.core.effect.ObservedStep;
import io.verity4j.core.engine.JavaModelChecker;
import io.verity4j.core.engine.TraceConformanceVerifier;
import io.verity4j.core.engine.VerificationOptions;
import io.verity4j.core.engine.VerificationReport;
import io.verity4j.core.purity.PurityRules;
import java.util.List;
import org.junit.jupiter.api.Test;

@Test
void verifiesPurityModelCheckingAndLiveConformance() {
    // 1. Static bytecode purity guard (extensible with domain-specific forbidden packages)
    PurityRules.forPackage("com.acme.orders.spec")
            .forbidPackages("org.springframework..")
            .check();

    // 2. Exhaustive model check: safety, monotonicity, idempotence, fairness, liveness, dead effects
    VerificationReport<OrderState> report = JavaModelChecker.verify(
            new OrderApprovalSpec(),
            VerificationOptions.defaults()
                    .withCheckDeadEffects(true)
                    .withSymmetryReduction(true)
                    .withWorkers(4));
    report.assertPassed();

    // 3. Effect-aware 64-char SHA-256 behavioral digest for CI governance
    String fingerprint = report.graphFingerprint();

    // 4. Programmatic sub-millisecond trace conformance (verifies state transitions and effects)
    List<ObservedStep<OrderState>> observedSteps = List.of(/* recorded runtime transitions */);
    TraceConformanceVerifier.ConformanceResult liveCheck =
            TraceConformanceVerifier.verify(report.graph(), OrderState.initial(), observedSteps);
    assertThat(liveCheck.valid()).isTrue();
}
```

**What happens during `./gradlew test`:** Running `./gradlew test` executes all four checks with zero custom compiler plugins, external binaries, or DSLs. `PurityRules` scans compiled `.class` bytecode to reject forbidden I/O or mutable fields, `JavaModelChecker.verify(...)` runs every safety, idempotence, fairness, liveness, and dead-effect check, pinning `report.graphFingerprint()` in CI catches unintended behavioral changes even when invariants still pass, and `TraceConformanceVerifier` (in `verity4j-core`, used in tests/CI or an opt-in verification harness so production workflow services stay strictly on zero-dependency `verity4j-api`) validates observed `ObservedStep` traces (including emitted effects by default, and exact typed arguments under `ConformanceOptions.strict()`) against the verified `StateGraph` in under 1 ms. When you want a visual diagram for an RFC or compliance sign-off, you can export the verified state graph directly to Mermaid `stateDiagram-v2` so documentation stays derived from verified code rather than maintained by hand.

### 3.7 Quick Reference: `verity4j` Annotations and When They Run

All annotations below live in `io.verity4j.core.annotation.*` (inside zero-dependency `verity4j-api`). Each is evaluated during `./gradlew test` by the engine listed on the right:

| Annotation | Role on your spec class | Evaluated during `./gradlew test` by |
| :--- | :--- | :--- |
| `@VerifiedWorkflow` | Marks the pure state-machine spec class | Tier-1 (`JavaModelChecker`), Tier-2 (`PropertyExplorer`), and `PurityRules` |
| `@InitialState` | Declares one or multiple starting states (`S`, `Set<S>`, `List<S>`, `Stream<S>`) | Tier-1 and Tier-2 |
| `@Action` | Marks a state transition method (`idempotent`, `fairness`, `fairGroup`) | Tier-1 and Tier-2 (`fairness` and `fairGroup` in Tier-1 only) |
| `@Range`, `@Domain` | Bounds finite `int` or `String` inputs (`Enum` and `boolean` are inferred automatically) | Tier-1 and Tier-2 |
| `@Arbitrary` | Draws `BigDecimal`, `String`, `int`, `long`, `boolean`, `Enum`, `LocalDate`, `Instant`, or custom `ArbitraryGenerator<T>` values from a `ChoiceTape` | Tier-2 (`PropertyExplorer`) |
| `@Symmetric` | Groups interchangeable `Enum` actors to collapse mirror-image permutations | Tier-1 (`JavaModelChecker`) |
| `@Invariant` | Safety condition that must hold on every reachable state | Tier-1 and Tier-2 |
| `@StepInvariant` | Transition rule that must hold across every `(prev, next)` step | Tier-1 and Tier-2 |
| `@Absorbing` | Marks terminal states that must never change under any action | Tier-1 and Tier-2 |
| `@Eventually`, `@LeadsTo`, `@AlwaysEventually`, `@EventuallyAlways`, `@StatePredicate` | Liveness and progress properties over fair paths (`@StatePredicate` names conditions for `@LeadsTo`) | Tier-1 (`JavaModelChecker`) |
| `@Goal` | Marks a reachability milestone for automatic shortest-trace synthesis | Tier-1 (`JavaModelChecker`) |

## 4. Under the Hood: Conceptual Architecture and Design Decisions

Section 3 showed how `verity4j` works in everyday Java and `./gradlew test`. Delivering sound formal verification on the JVM without a custom compiler or external DSL raises hard systems challenges: parallel nondeterminism, subtle fairness bugs, state-space explosion, and purity drift. Seven deliberate architectural decisions shape how `verity4j` solves them.

### 4.1 Why a Two-Tier Verification Engine on One Java Model

Exhaustive model checking and randomized property testing solve opposite halves of the correctness problem. Exhaustive search shines on finite coordination logic (phases, quorums, retries, aborts, timer races, and fairness), where a single missed interleaving can cause a deadlock or double execution. However, exhaustive search blows up immediately if you feed it `BigDecimal` currency values or arbitrary strings. Conversely, random fuzzing handles unbounded data effortlessly, but cannot *prove* absence of starvation or rare deadlocks.

Instead of splitting them into two disconnected tools, `verity4j` uses the exact same `@VerifiedWorkflow` programming model and safety annotations for both tiers during `./gradlew test`: **Tier-1** exhaustive state-graph verification (`JavaModelChecker`) for finite control planes (which can also be fuzzed in Tier-2), and **Tier-2** choice-tape property exploration (`PropertyExplorer`) for specs with unbounded `@Arbitrary` data domains.

### 4.2 Why Level-Synchronous Parallel BFS with Deterministic Merging

A classic pitfall in parallel model checkers is nondeterministic exploration: spawning worker threads that race to insert states into a shared concurrent map produces different state IDs, different counterexample traces, and different graph structures from run to run. On the JVM, reflection and collections add two extra hazards: `Class.getDeclaredMethods()` has no guaranteed order across runs, and JDK 9+ `Set.of`/`Map.of` randomize iteration order on every JVM launch.

`verity4j` avoids all three sources of nondeterminism by exploring **level by level** in Breadth-First Search order using cached `MethodHandle` invokers on the hot path. Within a BFS frontier (all newly discovered states at the current depth), node expansions are pure and read-only, so multiple worker threads can evaluate outgoing transitions in parallel with zero lock contention. Once the entire depth finishes, results are merged sequentially in canonical method-and-argument order. Combined with canonical serialization (which turns every record, set, and map into a deterministic sorted representation independent of per-JVM hash seeds), this guarantees:

* Minimal-length safety counterexamples (because the first violation discovered in BFS is guaranteed to be at minimum depth),
* Identical state graphs across single-threaded and multi-threaded runs, and
* A cross-JVM deterministic 64-character SHA-256 behavioral fingerprint covering initial states, reachable states, transitions, fairness modes, and emitted effects.

### 4.3 Why Recursive SCC Elimination and Guaranteed-Fair Lasso Counterexamples

A liveness violation is either a **deadlock** (no progress transition is enabled) or an infinite fair loop: a **strongly connected component (SCC)** of states where every state can reach every other state, letting the system cycle forever without making progress. Checking liveness under fairness is notoriously easy to get subtly wrong. Consider a 3-state loop `A -> B -> C -> A` that also contains an inner sub-loop `B <-> C`, where a Strongly Fair escape transition (an edge leaving the loop) is only enabled at `A`. A naive checker inspects the maximal SCC `{A, B, C}` (the largest mutually reachable cluster) once, sees that Strong Fairness can escape from `A`, discards the entire component, and **falsely passes a buggy model**, missing that the system can loop `B <-> C` forever without ever visiting `A`.

`verity4j` prevents this with **Emerson-Lei recursive state elimination** over **iterative Tarjan SCCs** (written iteratively rather than recursively so deep state graphs never hit `StackOverflowError`) under TLA+ stuttering semantics (where a system is allowed to take no-op steps leaving state unchanged unless fairness requires progress). Whenever a Strong Fairness group is enabled inside an SCC without being fulfilled (actually fired) on an internal edge of that SCC, the engine removes *only* the states where that group is enabled (`A` in the example above) and recursively re-decomposes the remaining subgraph (`{B, C}`), immediately exposing hidden sub-cycles.

Counterexample quality matters just as much. A repeating loop is only a genuinely fair execution if every Weakly Fair action is either taken or disabled somewhere in the loop, and every Strongly Fair action enabled in the loop is taken inside it. Returning the *shortest* cycle inside a violating SCC can still mislead a developer if that shorter loop skips the state where a Weakly Fair action was disabled or the internal edge that satisfied a fairness group. Instead, `verity4j` builds a **closed witness walk** starting and ending at a chosen anchor state (revisiting states if needed) that explicitly visits each required Weak Fairness disabling state and each required Weak or Strong Fairness internal edge before returning to the anchor. Every reported lasso counterexample is therefore a valid fair execution.

### 4.4 Partitioned Symmetry Reduction Without Masking Bugs

Multi-actor systems suffer from combinatorial blowup: three interchangeable reviewers can produce up to `3! = 6` mirror-image copies of the same state (and up to `7! = 5,040` for seven actors). Yet real workflows rarely have *total* symmetry (for example, primary reviewers `ALICE` and `BOB` are interchangeable, while `SEC_ONCALL` has distinct escalation-only privileges).

`verity4j` supports **partitioned symmetry** via named groups on enum constants, collapsing interchangeable actors while keeping asymmetric roles intact. Two soundness decisions make this safe:

* **Raw-before-canonical evaluation:** `@Invariant`, `@StepInvariant`, `@Absorbing`, and idempotence second-call checks always execute on the *raw* post-transition state before canonical relabeling (normalizing interchangeable actors, e.g., `BOB` -> `ALICE`). For example, if `humanApprove(s, BOB)` produces `{BOB}`, canonicalizing to `{ALICE}` before the idempotence re-call would invoke `humanApprove({ALICE}, BOB)` and falsely record a second approval or mask an asymmetric bug.
* **Graceful scaling beyond `7!`:** Up to `5,040` (`7!`) total permutations across all active symmetry groups in a state (for example, up to 7 interchangeable actors in a single group), the engine checks every valid permutation to find the lexicographically smallest serialized state. Above that threshold, it switches to a fast heuristic relabeling that erases symmetric actor names before sorting map entries and set elements, so ordering depends on structural roles rather than arbitrary enum names without factorial blowup.

### 4.5 Choice Tapes as a Universal, Domain-Agnostic Shrinking Mechanism

Building on Section 3.5 (and directly inspired by **Hypothesis/Conjecture**'s choice-sequence shrinking and **Blood**'s `std.Tape`), recording every random decision as a flat sequence of non-negative integers decouples test generation from shrinking, eliminating the need to write and compose bespoke shrinkers for every domain type and stateful command sequence.

In `verity4j`, every Tier-2 trial draws initial states, action selections, `BigDecimal` values, strings, dates, instants, ranges, and custom `ArbitraryGenerator<T>` values from an unbiased choice tape (using uniform bounded draws without modulo skew) encoded as compact variable-length integers (`v4j1_<base64url>`). When a failure occurs during `./gradlew test`, shrinking runs three completely generic passes across any workflow or domain:

1. Delete chunks of step slices (groups of decisions corresponding to whole workflow steps) via delta debugging (`ddmin`, trying halves, quarters, and then single steps) to discard irrelevant actions.
2. Binary-search individual choice integers toward zero to shrink monetary amounts, string lengths, and indices.
3. Run a final slice-deletion cleanup pass in case smaller values made earlier steps redundant.

Because the shrunk result is just a short byte array of integers, replaying it anywhere requires zero RNG state or seed gymnastics.

### 4.6 Enforcing Purity and Immutability Without a Custom Compiler

Standard `javac` enforces exhaustive `switch` handling over sealed `Effect` and `Outcome` types, but without compiler-enforced typed effects it cannot stop a spec method from calling `Instant.now()` or mutating a hidden field. `verity4j` closes that gap during `./gradlew test` from two directions:

* **Bytecode purity checks during `./gradlew test` (`PurityRules`):** Static architectural rules (powered internally by ArchUnit in `verity4j-core`) scan your compiled specification package bytecode to reject I/O, networking, SQL, clocks, randomness (`Random`, `SplittableRandom`, `java.util.random..`), atomics, locks, executors, `Thread` creation/virtual threads, `System.out`/`System.getProperty`/`System.exit`, `ProcessBuilder`, `Runtime`, `ThreadLocal`, and non-final fields. On `@VerifiedWorkflow` classes, they also reject mutable instance fields (such as non-static `final List` or `final AtomicInteger`) and mutable collection instantiation inside constructors or static initializers, while still permitting `static final` constants backed by `List.of(...)` and local temporary builders inside action methods before copying into immutable collections.
* **Verification-time structural immutability on every transition:** During `./gradlew test`, both verification engines (`JavaModelChecker` and `PropertyExplorer`) enforce Java `record` states via a strict recursive allowlist (primitives, boxed wrappers, `String`, enums, `BigDecimal`/`BigInteger`, `UUID`, immutable `java.time` types, `Optional`, Java records, known immutable JDK collections/maps, and exact classes opted in via `withAllowedValueTypes(...)`). They reject arrays, mutable JDK containers, `Collections.unmodifiable*` wrapper traps, and arbitrary custom POJOs on every initial state, transition, and idempotence re-invocation, while adding zero proxy or reflection overhead to production execution.

### 4.7 Separating Locally Observable State from External Ground Truth via Closed-World Composition

A subtle trap in verifying real distributed systems is embedding hidden external state (such as whether a remote database committed before a network timeout) directly inside your production workflow state. Doing so forces production code to either rely on fake simulation hints or perform redundant probes just to satisfy the state machine.

Your production transition logic still lives in **one** pure `@VerifiedWorkflow` class. When you also want to prove end-to-end guarantees against hidden remote state, `verity4j` uses **closed-world composition**, composing your production workflow spec with an explicit finite model of the external environment inside one joint verification state space (explicitly modeling the workflow and environment together rather than constructing a refinement mapping):

* Your production `@VerifiedWorkflow` (in `src/main/java`) tracks **strictly locally observable state** and emits typed effects (`ExecuteTool`, `ProbeToolStatus`, `CompensateTool`) with zero knowledge of hidden remote ground truth until an explicit probe completes.
* An optional, test-only **closed-world composition spec** (in `src/test/java`) delegates directly to your production spec while pairing its state with a small model of the external target's ground truth. Because it runs *only during `./gradlew test`* and is never deployed in production, it proves end-to-end system properties like "never execute twice once applied" and "local belief converges to remote truth after reconciliation" over the exact production transition methods.
* Because your production spec tracks strictly locally observable state, any runtime shell already has every field needed to record observed transitions and emitted effects and validate live traces programmatically against the observable spec's precomputed `StateGraph` (including joint symmetry-aware effect and argument verification) in **under 1 ms** with no external oracle required.

## 5. Ecosystem Comparison

| Tool / Framework | Primary Verification Target | Spec = Production Code? | Exhaustive State and LTL Fairness? | Unbounded Property Shrinking? | Static Purity / Runtime Conformance? |
| :--- | :--- | :--- | :--- | :--- | :--- |
| **`verity4j`** | Stateful and concurrent Java workflow state machines | **Yes** (one pure Java 21+ class) | **Yes** (BFS, WF/SF, LTL lassos, symmetry) | **Yes** (`ChoiceTape` + `v4j1_` tokens) | **Yes** (`PurityRules` + `<1 ms` `TraceConformanceVerifier`) |
| **TLA+ / TLC** | High-level distributed protocol designs | No (separate `.tla` DSL; manual translation) | **Yes** (industry gold standard) | No | No (design-time only) |
| **jqwik** | General Java property-based unit tests | Tests production code directly | No (no state-graph BFS or LTL fairness) | **Yes** (type-based shrinkers) | No |
| **ArchUnit** | Bytecode architecture and dependency rules | Analyzes compiled JVM classes | No | No | Static architecture rules only (used internally by `verity4j-core`) |
| **Java Pathfinder (JPF)** | Low-level JVM bytecode interleavings | Runs bytecode on custom JVM | **Yes** (JVM thread schedules; heavy overhead) | No | No (custom JVM, not JUnit 5 library) |
| **Lincheck** | Concurrent lock-free JVM data structures | Tests Java classes directly | Bounded linearizability schedules | Minimal interleaving traces | Data-structure linearizability (no workflow LTL/effects) |
| **Temporal / Spring State Machine** | Durable workflow execution / runtime FSM orchestration | Runtime execution engine only | No (does not prove invariants or fairness) | No | Infrastructure durability/routing (complementary to `verity4j`) |

## 6. Measured Scaling Performance and Concrete Proof Points

### Measured Scaling Benchmarks (`./gradlew benchmark`)

Running `./gradlew benchmark` executes `ModelCheckerScalingBenchmarkTest` over a synthetic 2D grid workflow (`SyntheticScalingGridSpec`, exercising BFS exploration, `@Invariant`, `@StepInvariant`, and typed effects with `checkIdempotence(false)` and `checkLiveness(false)`) across `1,000`, `10,000`, and `50,000` reachable states, comparing single-worker (`W1`) and deterministic 4-worker (`W4`) level-synchronous BFS while asserting identical `StateGraph` fingerprints across worker counts:

| States | Transitions | W1 Time | W1 Throughput | W4 Time | W4 Throughput | Speedup | Heap Delta MB (W1 / W4) |
| ---: | ---: | ---: | ---: | ---: | ---: | ---: | ---: |
| 1,000 | 3,385 | 12.89 ms | 77,564 states/s (262,555 tr/s) | 11.73 ms | 85,271 states/s (288,644 tr/s) | 1.10x | 4.78 / 7.09 |
| 10,000 | 34,600 | 101.09 ms | 98,923 states/s (342,275 tr/s) | 55.11 ms | 181,451 states/s (627,820 tr/s) | 1.83x | 0.00 / 0.00 |
| 50,000 | 174,050 | 375.46 ms | 133,171 states/s (463,568 tr/s) | 349.19 ms | 143,190 states/s (498,443 tr/s) | 1.08x | 28.07 / 52.57 |

*Measured on Apple Silicon macOS (OpenJDK 25, `--release 21` bytecode). `Heap Delta MB` reports `max(0, afterUsed - beforeUsed)` across each run, so a `0.00` reading reflects a GC cycle reclaiming short-lived objects between snapshots.*

### Reference Showcases in `verity4j-examples`

The repository ships with three runnable showcases backed by **299 passing JUnit 5 tests** across 5 modules (including adversarial soundness suites, classpath isolation guards, effect-sabotage controls, example hygiene rules, and anti-vacuous mutation gates proving the verifier fails on intentionally broken specs):

1. **AI Agent High-Risk Action Approval (with Temporal adapter):** [AgentActionSpec.java](verity4j-examples/src/main/java/com/example/verified/spec/AgentActionSpec.java) and [AgentActionSpecVerificationTest.java](verity4j-examples/src/test/java/com/example/verified/AgentActionSpecVerificationTest.java). Models 2-of-N distinct quorum (`@Symmetric` primary reviewers plus a non-symmetric escalation reviewer), plan revisions clearing stale approvals, fair two-stage SLA timers, single-probe ambiguous timeout reconciliation, and mid-flight abort rollback. Separates the pure production spec (`AgentActionSpec` in `src/main/java`, 146 states) from the test-only closed-world composition (`AgentActionSystemSpec` in `src/test/java`, 170 states, synthesizing 11 shortest `@Goal` traces replayed via `TemporalConformanceRunner` and `WorkflowReplayer`).
2. **Strong vs. Weak Fairness Lock Contention:** [FairLockSpec.java](verity4j-examples/src/main/java/com/example/verified/lock/FairLockSpec.java) and [FairLockVerificationTest.java](verity4j-examples/src/test/java/com/example/verified/FairLockVerificationTest.java). Contrasts `FairLockSpec` (`src/main/java`, passing under `Fairness.STRONG`) against `WeakFairLockSpec` (`src/test/java`, failing `@AlwaysEventually` with the guaranteed-fair starvation lasso shown in Section 3.3).
3. **Unbounded `BigDecimal` Ledger Conservation:** [LedgerRefundSpec.java](verity4j-examples/src/main/java/com/example/verified/ledger/LedgerRefundSpec.java) and [LedgerRefundPropertyTest.java](verity4j-examples/src/test/java/com/example/verified/LedgerRefundPropertyTest.java). Verifies conservation of funds over `@Arbitrary BigDecimal` charges and refunds, contrasting against `LedgerRefundBuggySpec` (`src/test/java`, shrunk and replayed via `v4j1_BgKTogQBAAGwoQQ` as shown in Section 3.5).

<details>
<summary><strong>Repository Layout and Interactive DemoApp REST Endpoints</strong></summary>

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

Optional `DemoApp` flags (`./gradlew :verity4j-examples:run --args="--port 8081"` or `--args="--temporal-address 127.0.0.1:7233"`):

| Method and Path | Description |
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

</details>

## 7. Honest Boundaries and What Comes Next

`verity4j` is intentionally candid about the boundary between a JVM library and a greenfield language like Blood:

* **Library guardrails vs. language type-and-effect systems:** Blood enforces typed effects and memory safety in its compiler. `verity4j` achieves strong practical guarantees on Java 21+ through `javac` exhaustiveness over sealed effects/outcomes, bytecode purity rules, and verification-time immutability checks on records during `./gradlew test`, while acknowledging that Java itself always permits escape hatches outside checked packages.
* **Finite control planes vs. unbounded data:** Exhaustive state exploration always requires finite domains. Pairing exhaustive Tier-1 model checking with Tier-2 choice-tape property testing using the same `@VerifiedWorkflow` model gives teams mathematical rigor on concurrency and fairness alongside thorough coverage of unbounded business data.

**What comes next (toward `1.0.0`):**

* **Maven Central binary release (`0.9.0`):** Publish signed artifacts (`verity4j-api`, `verity4j-core`, `verity4j-temporal`, `verity4j-temporal-testing`) to Sonatype Central Portal once early community API feedback settles.
* **Hybrid Tier-1 + Tier-2 specs and precomputed `StateGraph` export:** Allow pairing a representative finite model domain alongside `@Arbitrary` on the same spec class, and support serializing verified `StateGraph` snapshots for lightweight production trace conformance without rebuilding the graph at startup.
* **Zero-boilerplate JUnit 5 extension and broader runtime adapters:** Add an optional JUnit 5 extension to reduce test setup boilerplate and expand thin runtime conformance adapters beyond Temporal (e.g., Spring/Kafka or Restate).

Because `verity4j-api` has zero dependencies and `verity4j-core` is completely framework-agnostic, any Java team can start formally verifying stateful business logic inside `./gradlew test` today, and attach thin runtime conformance adapters for whatever infrastructure they already operate.
