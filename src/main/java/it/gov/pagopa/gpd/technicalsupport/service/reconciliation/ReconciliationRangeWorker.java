package it.gov.pagopa.gpd.technicalsupport.service.reconciliation;

import it.gov.pagopa.gpd.technicalsupport.model.reconciliation.ReconciliationRangeAction;
import it.gov.pagopa.gpd.technicalsupport.model.reconciliation.ReconciliationRangeSnapshot;
import it.gov.pagopa.gpd.technicalsupport.model.reconciliation.ReconciliationRangeStepResult;
import it.gov.pagopa.gpd.technicalsupport.service.reconciliation.store.cosmos.CosmosReconciliationRangeStore;
import java.time.Duration;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import lombok.extern.slf4j.Slf4j;

/**
 * Polls one persisted execution. A failed step must be investigated and reloaded, never blindly retried.
 *
 * <p>STOPPED is a worker result, not a persisted range status. Graceful stop releases ownership while
 * preserving RUNNING and all progress, so a later worker can acquire the same execution again.
 */
@Slf4j
public class ReconciliationRangeWorker {
  private static final Duration DEFAULT_POLL_INTERVAL = Duration.ofSeconds(30);
  private static final Set<ReconciliationRangeAction> TERMINAL = Set.of(
      ReconciliationRangeAction.COMPLETED, ReconciliationRangeAction.FAILED,
      ReconciliationRangeAction.BLOCKED, ReconciliationRangeAction.PAUSED);
  private final CosmosReconciliationRangeStore store;
  private final ReconciliationRangeLease lease;
  private final ReconciliationRangeOrchestrator orchestrator;
  private final Duration pollInterval;

  public ReconciliationRangeWorker(
      CosmosReconciliationRangeStore store, ReconciliationRangeLease lease,
      ReconciliationRangeOrchestrator orchestrator) {
    this(store, lease, orchestrator, DEFAULT_POLL_INTERVAL);
  }

  public ReconciliationRangeWorker(
      CosmosReconciliationRangeStore store, ReconciliationRangeLease lease,
      ReconciliationRangeOrchestrator orchestrator, Duration pollInterval) {
    if (pollInterval == null || pollInterval.compareTo(Duration.ofSeconds(1)) < 0
        || pollInterval.compareTo(DEFAULT_POLL_INTERVAL) > 0) {
      throw new IllegalArgumentException("Polling interval must be between 1 and 30 seconds");
    }
    this.store = Objects.requireNonNull(store);
    this.lease = Objects.requireNonNull(lease);
    this.orchestrator = Objects.requireNonNull(orchestrator);
    this.pollInterval = pollInterval;
  }

  public ReconciliationRangeStepResult run(
      String executionId, UUID ownerId, ReconciliationRangeStopSignal stop) {
    Objects.requireNonNull(ownerId, "ownerId");
    Objects.requireNonNull(stop, "stop signal");
    var current = store.get(executionId);
    var terminal = terminalStatus(current.document().status());
    if (terminal.isPresent()) {
      return new ReconciliationRangeStepResult(current, terminal.orElseThrow());
    }
    if (stopping(stop)) {
      return new ReconciliationRangeStepResult(current, ReconciliationRangeAction.STOPPED);
    }
    current = lease.acquire(executionId, ownerId, ReconciliationRangeLease.DEFAULT_LEASE_SECONDS);
    while (!stopping(stop)) {
      var result = orchestrator.step(current, ownerId);
      current = result.snapshot();
      log.info("Range execution={} day={} action={} completed={} remaining={}",
          current.document().executionId(), current.document().currentDay(), result.action(),
          current.document().completedDays(), current.document().remainingDays());
      if (TERMINAL.contains(result.action())) {
        return result;
      }
      if (waitIfRequired(result.action(), stop)) {
        break;
      }
    }
    return release(current, ownerId);
  }

  private boolean waitIfRequired(ReconciliationRangeAction action, ReconciliationRangeStopSignal stop) {
    if (action == ReconciliationRangeAction.ADVANCED) {
      return false;
    }
    if (action != ReconciliationRangeAction.WAIT) {
      throw new IllegalStateException("Unexpected range action: " + action);
    }
    try {
      return stop.await(pollInterval);
    } catch (InterruptedException error) {
      Thread.currentThread().interrupt();
      return true;
    }
  }

  private boolean stopping(ReconciliationRangeStopSignal stop) {
    return stop.isStopRequested() || Thread.currentThread().isInterrupted();
  }

  private Optional<ReconciliationRangeAction> terminalStatus(String status) {
    return switch (status) {
      case "COMPLETED" -> Optional.of(ReconciliationRangeAction.COMPLETED);
      case "FAILED" -> Optional.of(ReconciliationRangeAction.FAILED);
      case "BLOCKED" -> Optional.of(ReconciliationRangeAction.BLOCKED);
      case "PAUSED" -> Optional.of(ReconciliationRangeAction.PAUSED);
      default -> Optional.empty();
    };
  }

  private ReconciliationRangeStepResult release(ReconciliationRangeSnapshot current, UUID ownerId) {
    // Temporarily clear an interrupt so conditional cleanup can run, then restore the caller's flag.
    boolean interrupted = Thread.interrupted();
    try {
      return new ReconciliationRangeStepResult(lease.release(current, ownerId), ReconciliationRangeAction.STOPPED);
    } finally {
      if (interrupted) {
        Thread.currentThread().interrupt();
      }
    }
  }
}
