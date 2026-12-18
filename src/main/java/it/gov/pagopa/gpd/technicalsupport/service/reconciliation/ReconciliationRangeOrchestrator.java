package it.gov.pagopa.gpd.technicalsupport.service.reconciliation;

import it.gov.pagopa.gpd.technicalsupport.client.reconciliation.ReconciliationDailyApiClient;
import it.gov.pagopa.gpd.technicalsupport.exception.ReconciliationDailyApiRejectedException;
import it.gov.pagopa.gpd.technicalsupport.exception.ReconciliationDailyRunChangedException;
import it.gov.pagopa.gpd.technicalsupport.exception.ReconciliationDailyRunInvalidException;
import it.gov.pagopa.gpd.technicalsupport.exception.ReconciliationDailySubmissionUnknownException;
import it.gov.pagopa.gpd.technicalsupport.exception.ReconciliationRangeDispatchConflictException;
import it.gov.pagopa.gpd.technicalsupport.model.gpd.ServiceType;
import it.gov.pagopa.gpd.technicalsupport.model.reconciliation.ReconciliationDailyRunSnapshot;
import it.gov.pagopa.gpd.technicalsupport.model.reconciliation.ReconciliationRangeAction;
import it.gov.pagopa.gpd.technicalsupport.model.reconciliation.ReconciliationRangeSnapshot;
import it.gov.pagopa.gpd.technicalsupport.model.reconciliation.ReconciliationRangeStepResult;
import it.gov.pagopa.gpd.technicalsupport.model.reconciliation.ReconciliationRunStatus;
import it.gov.pagopa.gpd.technicalsupport.service.reconciliation.reader.CosmosReconciliationDailyRunReader;
import java.time.Clock;
import java.time.DateTimeException;
import java.time.Duration;
import java.time.LocalDate;
import java.time.OffsetDateTime;
import java.time.format.DateTimeParseException;
import java.util.List;
import java.util.Objects;
import java.util.Optional;
import java.util.UUID;

/** Executes one bounded step for an already acquired range. Per-step state is never shared. */
public class ReconciliationRangeOrchestrator {
  private static final String COMPLETED = "COMPLETED";
  private static final String STATE = "state";
  private static final String ACKNOWLEDGED = "ACKNOWLEDGED";
  private static final String OBSERVED = "OBSERVED";
  private static final String DAILY_EXECUTION_ID = "dailyExecutionId";
  private final ReconciliationRangeLifecycle lifecycle;
  private final ReconciliationRangeDispatch dispatch;
  private final CosmosReconciliationDailyRunReader reader;
  private final ReconciliationDailyApiClient api;
  private final ReconciliationRangeCheckpoint checkpoints;
  private final Clock clock;
  private final Duration dailyTimeout;

  public ReconciliationRangeOrchestrator(
      ReconciliationRangeLifecycle lifecycle, ReconciliationRangeDispatch dispatch,
      CosmosReconciliationDailyRunReader reader, ReconciliationDailyApiClient api,
      ReconciliationRangeCheckpoint checkpoints, Clock clock, Duration dailyTimeout) {
    if (dailyTimeout == null || dailyTimeout.isZero() || dailyTimeout.isNegative()) {
      throw new IllegalArgumentException("Daily timeout must be positive");
    }
    this.lifecycle = Objects.requireNonNull(lifecycle);
    this.dispatch = Objects.requireNonNull(dispatch);
    this.reader = Objects.requireNonNull(reader);
    this.api = Objects.requireNonNull(api);
    this.checkpoints = Objects.requireNonNull(checkpoints);
    this.clock = Objects.requireNonNull(clock);
    this.dailyTimeout = dailyTimeout;
  }

  public ReconciliationRangeStepResult step(ReconciliationRangeSnapshot current, UUID ownerId) {
    String status = current.document().status();
    if (COMPLETED.equals(status) || "FAILED".equals(status)
        || "BLOCKED".equals(status) || "PAUSED".equals(status)) {
      return new ReconciliationRangeStepResult(current, ReconciliationRangeAction.valueOf(status));
    }
    var renewed = lifecycle.renew(current, ownerId);
    return new DailyStep(renewed, ownerId).execute();
  }

  private final class DailyStep {
    private ReconciliationRangeSnapshot current;
    private final UUID ownerId;

    private DailyStep(ReconciliationRangeSnapshot current, UUID ownerId) {
      this.current = current;
      this.ownerId = ownerId;
    }

    private ReconciliationRangeStepResult execute() {
      try {
        return executeOwned();
      } catch (ReconciliationDailyRunChangedException | ReconciliationDailyRunInvalidException
          | ReconciliationRangeDispatchConflictException error) {
        return halt(ReconciliationRangeAction.BLOCKED, error.getClass().getSimpleName(), error.getMessage());
      }
    }

    private ReconciliationRangeStepResult executeOwned() {
      var preparation = dispatch.prepare(current, ownerId);
      current = preparation.snapshot();
      var run = read();
      if (run.isPresent()) {
        return evaluate(run.orElseThrow());
      }
      if (preparation.created()) {
        return submit();
      }
      if (ACKNOWLEDGED.equals(current.document().currentDispatch().get(STATE))) {
        return awaitRun();
      }
      return halt(ReconciliationRangeAction.BLOCKED, "PREPARED_RUN_NOT_FOUND",
          "Persisted intent has no visible daily run; do not resubmit automatically");
    }

    private ReconciliationRangeStepResult submit() {
      lifecycle.assertOwned(current, ownerId);
      try {
        var reply = api.startDay(day(), services());
        current = dispatch.acknowledge(current, ownerId, reply.executionId());
      } catch (ReconciliationDailyApiRejectedException error) {
        return halt(ReconciliationRangeAction.FAILED, "API_REJECTED", error.getMessage());
      } catch (ReconciliationDailySubmissionUnknownException error) {
        var run = read();
        if (run.isPresent()) {
          return evaluate(run.orElseThrow());
        }
        return halt(ReconciliationRangeAction.BLOCKED, "SUBMISSION_UNKNOWN",
            "API outcome is unknown and no daily run is visible; do not resubmit");
      }
      var run = read();
      return run.isPresent() ? evaluate(run.orElseThrow()) : awaitRun();
    }

    private Optional<ReconciliationDailyRunSnapshot> read() {
      var intent = current.document().currentDispatch();
      String expected = (String) intent.get(DAILY_EXECUTION_ID);
      String strict = OBSERVED.equals(intent.get(STATE)) ? expected : null;
      var result = reader.read(day(), services(), strict);
      if (result.isPresent() && expected != null
          && !expected.equals(result.orElseThrow().document().executionId())) {
        throw new ReconciliationDailyRunChangedException("Daily run differs from persisted API acknowledgement");
      }
      return result;
    }

    private ReconciliationRangeStepResult evaluate(ReconciliationDailyRunSnapshot daily) {
      current = dispatch.observe(current, ownerId, daily.document());
      if (daily.document().status() == ReconciliationRunStatus.FAILED) {
        return halt(ReconciliationRangeAction.FAILED, "DAILY_RUN_FAILED", "Inspect the failed daily run");
      }
      if (daily.document().status() != ReconciliationRunStatus.DONE) {
        return awaitRun();
      }
      try {
        current = checkpoints.completeDay(current, ownerId, daily);
      } catch (IllegalArgumentException | DateTimeException error) {
        String message = error.getMessage();
        return halt(ReconciliationRangeAction.BLOCKED, "INVALID_DAILY_RESULT",
            message == null || message.isBlank() ? "Invalid daily completion data or counters" : message);
      }
      var action = COMPLETED.equals(current.document().status())
          ? ReconciliationRangeAction.COMPLETED : ReconciliationRangeAction.ADVANCED;
      return new ReconciliationRangeStepResult(current, action);
    }

    private ReconciliationRangeStepResult awaitRun() {
      Object createdAt = current.document().currentDispatch().get("createdAt");
      if (!(createdAt instanceof String timestamp) || timestamp.isBlank()) {
        throw new ReconciliationRangeDispatchConflictException("Missing dispatch creation timestamp");
      }
      java.time.Instant started;
      try {
        started = OffsetDateTime.parse(timestamp).toInstant();
      } catch (DateTimeParseException error) {
        throw new ReconciliationRangeDispatchConflictException("Invalid dispatch creation timestamp", error);
      }
      if (Duration.between(started, clock.instant()).compareTo(dailyTimeout) >= 0) {
        return halt(ReconciliationRangeAction.BLOCKED, "DAILY_TIMEOUT", "Daily monitoring deadline exceeded");
      }
      lifecycle.assertOwned(current, ownerId);
      return new ReconciliationRangeStepResult(current, ReconciliationRangeAction.WAIT);
    }

    private LocalDate day() {
      return LocalDate.parse(current.document().currentDay());
    }

    private List<ServiceType> services() {
      return current.document().serviceTypes().stream().map(ServiceType::valueOf).toList();
    }

    private ReconciliationRangeStepResult halt(ReconciliationRangeAction action, String code, String message) {
      current = lifecycle.halt(current, ownerId, action, code, message);
      return new ReconciliationRangeStepResult(current, action);
    }
  }
}
