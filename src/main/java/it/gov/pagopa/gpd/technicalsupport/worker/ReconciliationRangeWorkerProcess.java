package it.gov.pagopa.gpd.technicalsupport.worker;

import it.gov.pagopa.gpd.technicalsupport.exception.ReconciliationRangeLeaseBusyException;
import it.gov.pagopa.gpd.technicalsupport.exception.ReconciliationRangeLeaseLostException;
import it.gov.pagopa.gpd.technicalsupport.service.reconciliation.ReconciliationRangeStopSignal;
import it.gov.pagopa.gpd.technicalsupport.service.reconciliation.ReconciliationRangeWorker;
import it.gov.pagopa.gpd.technicalsupport.service.reconciliation.store.cosmos.CosmosReconciliationRangeStore;
import java.util.UUID;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;

@Slf4j
@RequiredArgsConstructor
public class ReconciliationRangeWorkerProcess {
  public static final int ERROR = 1;
  private final ReconciliationRangeWorkerProperties properties;
  private final CosmosReconciliationRangeStore store;
  private final ReconciliationRangeWorker worker;

  public int execute(ReconciliationRangeStopSignal stop) {
    String executionId = properties.getExecutionId().toString();
    int exitCode;
    try {
      exitCode = executeRange(executionId, stop);
    } catch (ReconciliationRangeLeaseBusyException error) {
      log.warn("Range worker cannot acquire an active lease; execution={}: {}", executionId, error.getMessage());
      exitCode = 4;
    } catch (ReconciliationRangeLeaseLostException error) {
      log.warn("Range worker lost ownership; execution={}: {}", executionId, error.getMessage());
      exitCode = 5;
    } catch (RuntimeException error) {
      log.error("Range worker failed; execution={}", executionId, error);
      exitCode = ERROR;
    }
    return exitCode;
  }

  private int executeRange(String executionId, ReconciliationRangeStopSignal stop) {
    var existing = store.get(executionId);
    if (!properties.getEnvironment().equals(existing.document().environment())) {
      log.error("Worker environment does not match persisted range; execution={}", executionId);
      return ERROR;
    }
    UUID ownerId = UUID.randomUUID();
    var result = worker.run(executionId, ownerId, stop);
    log.info("Range worker finished; execution={} action={} completed={} remaining={}",
        executionId, result.action(), result.snapshot().document().completedDays(),
        result.snapshot().document().remainingDays());
    return switch (result.action()) {
      case COMPLETED -> 0;
      case BLOCKED -> 2;
      case FAILED -> 3;
      case PAUSED -> 6;
      case STOPPED -> 130;
      default -> ERROR;
    };
  }
}
