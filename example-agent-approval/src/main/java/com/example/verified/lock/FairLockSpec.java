package com.example.verified.lock;

import io.verifiedworkflow.core.annotation.Action;
import io.verifiedworkflow.core.annotation.AlwaysEventually;
import io.verifiedworkflow.core.annotation.Fairness;
import io.verifiedworkflow.core.annotation.InitialState;
import io.verifiedworkflow.core.annotation.Invariant;
import io.verifiedworkflow.core.annotation.VerifiedWorkflow;
import io.verifiedworkflow.core.effect.Effect;
import io.verifiedworkflow.core.effect.StepResult;
import java.util.Objects;
import java.util.Set;

/**
 * Multi-initial-state lock-contention showcase proving Strong Fairness (Fairness.STRONG)
 * guarantees starvation-free recurrence (@AlwaysEventually) where Weak Fairness fails.
 */
@VerifiedWorkflow(name = "FairLock")
public final class FairLockSpec {

    public enum LockHolder {
        NONE,
        ACTOR_A,
        ACTOR_B
    }

    public record LockState(LockHolder holder, boolean aWaiting, boolean bWaiting) {
        public LockState {
            Objects.requireNonNull(holder, "holder");
        }
    }

    @InitialState
    public Set<LockState> initialStates() {
        return Set.of(
                new LockState(LockHolder.NONE, false, false),
                new LockState(LockHolder.ACTOR_B, false, false));
    }

    @Action(fairness = Fairness.WEAK, fairGroup = "requestA")
    public StepResult<LockState, Effect> requestA(LockState s) {
        if (s.aWaiting() || s.holder() == LockHolder.ACTOR_A) {
            return StepResult.disabled();
        }
        return StepResult.of(
                new LockState(s.holder(), true, s.bWaiting()),
                "Actor A requests lock");
    }

    @Action
    public StepResult<LockState, Effect> requestB(LockState s) {
        if (s.bWaiting() || s.holder() == LockHolder.ACTOR_B) {
            return StepResult.disabled();
        }
        return StepResult.of(
                new LockState(s.holder(), s.aWaiting(), true),
                "Actor B requests lock");
    }

    @Action(fairness = Fairness.STRONG, fairGroup = "acquireA")
    public StepResult<LockState, Effect> acquireA(LockState s) {
        if (s.holder() != LockHolder.NONE || !s.aWaiting()) {
            return StepResult.disabled();
        }
        return StepResult.of(
                new LockState(LockHolder.ACTOR_A, false, s.bWaiting()),
                "Actor A acquires lock");
    }

    @Action
    public StepResult<LockState, Effect> acquireB(LockState s) {
        if (s.holder() != LockHolder.NONE || !s.bWaiting()) {
            return StepResult.disabled();
        }
        return StepResult.of(
                new LockState(LockHolder.ACTOR_B, s.aWaiting(), false),
                "Actor B acquires lock");
    }

    @Action(fairness = Fairness.WEAK, fairGroup = "releaseA")
    public StepResult<LockState, Effect> releaseA(LockState s) {
        if (s.holder() != LockHolder.ACTOR_A) {
            return StepResult.disabled();
        }
        return StepResult.of(
                new LockState(LockHolder.NONE, s.aWaiting(), s.bWaiting()),
                "Actor A releases lock");
    }

    @Action(fairness = Fairness.WEAK, fairGroup = "releaseB")
    public StepResult<LockState, Effect> releaseB(LockState s) {
        if (s.holder() != LockHolder.ACTOR_B) {
            return StepResult.disabled();
        }
        return StepResult.of(
                new LockState(LockHolder.NONE, s.aWaiting(), s.bWaiting()),
                "Actor B releases lock");
    }

    @Invariant("Mutual exclusion: holder is always a single valid state")
    public boolean mutualExclusion(LockState s) {
        return s.holder() != null
                && !(s.holder() == LockHolder.ACTOR_A && s.aWaiting())
                && !(s.holder() == LockHolder.ACTOR_B && s.bWaiting());
    }

    @AlwaysEventually("Actor A enters critical section infinitely often under Strong Fairness")
    public boolean actorAEntersInfinitelyOften(LockState s) {
        return s.holder() == LockHolder.ACTOR_A;
    }
}
