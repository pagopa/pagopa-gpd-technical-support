package it.gov.pagopa.gpd.technicalsupport.worker;

import it.gov.pagopa.gpd.technicalsupport.exception.ReconciliationRangeLeaseBusyException;
import it.gov.pagopa.gpd.technicalsupport.exception.ReconciliationRangeLeaseLostException;
import it.gov.pagopa.gpd.technicalsupport.model.reconciliation.ReconciliationRangeAction;
import it.gov.pagopa.gpd.technicalsupport.service.reconciliation.ReconciliationRangeStopSignal;
import it.gov.pagopa.gpd.technicalsupport.service.reconciliation.ReconciliationRangeWorker;
import it.gov.pagopa.gpd.technicalsupport.service.reconciliation.reader.CosmosReconciliationRangeDiscovery;
import it.gov.pagopa.gpd.technicalsupport.service.reconciliation.store.cosmos.CosmosReconciliationRangeStore;
import java.time.Duration;
import java.util.Objects;
import java.util.Set;
import java.util.UUID;
import lombok.extern.slf4j.Slf4j;

/**
 * Runs ranges sequentially; the existing worker acquires
 * and renews each range lease.
 */
@Slf4j
public class ReconciliationRangeDispatcher {

  private static final Set<String> ENVIRONMENTS =
      Set.of("dev", "uat", "prod");

  private static final Set<ReconciliationRangeAction> FINISHED = Set.of(
      ReconciliationRangeAction.COMPLETED,
      ReconciliationRangeAction.FAILED,
      ReconciliationRangeAction.BLOCKED,
      ReconciliationRangeAction.PAUSED);

  private final String environment;
  private final CosmosReconciliationRangeDiscovery discovery;
  private final CosmosReconciliationRangeStore store;
  private final ReconciliationRangeWorker worker;
  private final Duration scanInterval;
  private final int pageSize;

  public ReconciliationRangeDispatcher(
      String environment,
      CosmosReconciliationRangeDiscovery discovery,
      CosmosReconciliationRangeStore store,
      ReconciliationRangeWorker worker,
      Duration scanInterval,
      int pageSize) {

    if (environment == null || !ENVIRONMENTS.contains(environment)) {
      throw new IllegalArgumentException(
          "Environment must be dev, uat or prod");
    }

    if (scanInterval == null
        || scanInterval.compareTo(Duration.ofSeconds(1)) < 0
        || scanInterval.compareTo(Duration.ofSeconds(30)) > 0) {
      throw new IllegalArgumentException(
          "Scan interval must be between 1 and 30 seconds");
    }

    if (pageSize < 1 || pageSize > 100) {
      throw new IllegalArgumentException(
          "Discovery page size must be between 1 and 100");
    }

    this.environment = environment;
    this.discovery = Objects.requireNonNull(discovery);
    this.store = Objects.requireNonNull(store);
    this.worker = Objects.requireNonNull(worker);
    this.scanInterval = scanInterval;
    this.pageSize = pageSize;
  }

  public void run(ReconciliationRangeStopSignal stop) {
    Objects.requireNonNull(stop, "stop signal");

    String continuationToken = null;

    while (!stopping(stop)) {
      var page = discovery.readPage(
          environment, continuationToken, pageSize);

      for (String executionId : page.executionIds()) {
        if (stopping(stop) || !executeCandidate(executionId, stop)) {
          return;
        }
      }

      continuationToken = page.continuationToken();

      // Throttle scans even when the page is empty
      // or every lease is busy.
      if (pause(stop)) {
        return;
      }
    }
  }

  private boolean executeCandidate(
      String executionId, ReconciliationRangeStopSignal stop) {

    var snapshot = store.get(executionId);

    if (!environment.equals(snapshot.document().environment())) {
      throw new IllegalStateException(
          "Candidate environment does not match dispatcher environment");
    }

    try {
      var result = worker.run(
          executionId, UUID.randomUUID(), stop);

      if (result.action() == ReconciliationRangeAction.STOPPED) {
        return false;
      }

      if (!FINISHED.contains(result.action())) {
        throw new IllegalStateException(
            "Unexpected worker outcome: " + result.action());
      }

      log.info(
          "Range dispatcher execution={} outcome={}",
          executionId, result.action());

    } catch (ReconciliationRangeLeaseBusyException
        | ReconciliationRangeLeaseLostException error) {

      log.info(
          "Range dispatcher skipped execution={}: {}",
          executionId, error.getMessage());
    }

    return true;
  }

  private boolean pause(ReconciliationRangeStopSignal stop) {
    try {
      return stop.await(scanInterval);
    } catch (InterruptedException error) {
      Thread.currentThread().interrupt();
      return true;
    }
  }

  private boolean stopping(ReconciliationRangeStopSignal stop) {
    return stop.isStopRequested()
        || Thread.currentThread().isInterrupted();
  }
}