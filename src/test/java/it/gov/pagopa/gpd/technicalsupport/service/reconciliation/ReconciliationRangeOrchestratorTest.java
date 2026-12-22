package it.gov.pagopa.gpd.technicalsupport.service.reconciliation;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

import com.azure.cosmos.CosmosException;
import it.gov.pagopa.gpd.technicalsupport.client.reconciliation.ReconciliationDailyApiClient;
import it.gov.pagopa.gpd.technicalsupport.config.reconciliation.ReconciliationProperties;
import it.gov.pagopa.gpd.technicalsupport.config.reconciliation.cosmos.ReconciliationCosmosProperties;
import it.gov.pagopa.gpd.technicalsupport.exception.ReconciliationDailyApiRejectedException;
import it.gov.pagopa.gpd.technicalsupport.exception.ReconciliationDailyRunChangedException;
import it.gov.pagopa.gpd.technicalsupport.exception.ReconciliationDailyRunInvalidException;
import it.gov.pagopa.gpd.technicalsupport.exception.ReconciliationDailySubmissionUnknownException;
import it.gov.pagopa.gpd.technicalsupport.exception.ReconciliationRangeCheckpointConflictException;
import it.gov.pagopa.gpd.technicalsupport.exception.ReconciliationRangeLeaseLostException;
import it.gov.pagopa.gpd.technicalsupport.model.gpd.ServiceType;
import it.gov.pagopa.gpd.technicalsupport.model.reconciliation.ReconciliationDailyRunSnapshot;
import it.gov.pagopa.gpd.technicalsupport.model.reconciliation.ReconciliationRangeAction;
import it.gov.pagopa.gpd.technicalsupport.model.reconciliation.ReconciliationRangeRequest;
import it.gov.pagopa.gpd.technicalsupport.model.reconciliation.ReconciliationRangeSnapshot;
import it.gov.pagopa.gpd.technicalsupport.model.reconciliation.ReconciliationRunResponse;
import it.gov.pagopa.gpd.technicalsupport.model.reconciliation.ReconciliationRunStatus;
import it.gov.pagopa.gpd.technicalsupport.model.reconciliation.cosmos.ReconciliationRangeDayDocument;
import it.gov.pagopa.gpd.technicalsupport.model.reconciliation.cosmos.ReconciliationRangeDocument;
import it.gov.pagopa.gpd.technicalsupport.model.reconciliation.cosmos.ReconciliationRunDocument;
import it.gov.pagopa.gpd.technicalsupport.service.reconciliation.mapper.ReconciliationRangeDocumentFactory;
import it.gov.pagopa.gpd.technicalsupport.service.reconciliation.reader.CosmosReconciliationDailyRunReader;
import it.gov.pagopa.gpd.technicalsupport.service.reconciliation.store.cosmos.CosmosReconciliationRangeCheckpointStore;
import it.gov.pagopa.gpd.technicalsupport.service.reconciliation.store.cosmos.CosmosReconciliationRangeStore;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDate;
import java.time.Month;
import java.time.ZoneOffset;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;
import org.junit.jupiter.params.provider.ValueSource;

class ReconciliationRangeOrchestratorTest {
  private static final UUID OWNER = UUID.fromString("c3875b73-5aeb-4b6d-a3c1-a5ad38033bb9");
  private static final UUID OTHER = UUID.fromString("f211d754-912c-41e1-9797-99a039a955de");
  private static final LocalDate FIRST = LocalDate.of(2026, Month.SEPTEMBER, 1);
  private static final LocalDate SECOND = FIRST.plusDays(1);
  private static final List<ServiceType> SERVICES = List.of(ServiceType.GPD);
  private CosmosReconciliationRangeStore store;
  private CosmosReconciliationRangeCheckpointStore checkpointStore;
  private CosmosReconciliationDailyRunReader reader;
  private ReconciliationDailyApiClient api;
  private ReconciliationRangeLease lease;
  private ReconciliationRangeDispatch dispatch;
  private ReconciliationRangeLifecycle lifecycle;
  private ReconciliationRangeCheckpoint checkpoints;
  private ReconciliationRangeOrchestrator orchestrator;
  private ReconciliationRangeSnapshot persisted;
  private Clock clock;
  private Instant now;
  private int writes;
  private final Map<LocalDate, ReconciliationDailyRunSnapshot> dailyRuns = new HashMap<>();
  private final Map<String, ReconciliationRangeDayDocument> days = new HashMap<>();

  @BeforeEach
  void setUp() {
    now = Instant.parse("2026-11-27T09:00:00Z");
    clock = mock(Clock.class);
    when(clock.instant()).thenAnswer(call -> now);
    var fixed = Clock.fixed(now, ZoneOffset.UTC);
    var factory = new ReconciliationRangeDocumentFactory(new ReconciliationRangeIdentity(),
        new ReconciliationRangeValidator(new ReconciliationProperties(), fixed), fixed);
    var request = new ReconciliationRangeRequest(FIRST, SECOND, SERVICES);
    var document = factory.newCreated("dev", "orchestrator-test", request).toBuilder()
        .status("RUNNING").ownerId(OWNER.toString()).leaseExpiresAt(now.plusSeconds(120).toString()).build();
    persisted = new ReconciliationRangeSnapshot(document, "etag-0");
    store = mock(CosmosReconciliationRangeStore.class);
    when(store.get(document.executionId())).thenAnswer(call -> persisted);
    when(store.replace(any(ReconciliationRangeSnapshot.class), any(ReconciliationRangeDocument.class)))
        .thenAnswer(call -> replace(call.getArgument(0), call.getArgument(1)));
    checkpointStore = mock(CosmosReconciliationRangeCheckpointStore.class);
    when(checkpointStore.commit(any(ReconciliationRangeSnapshot.class), any(ReconciliationRangeDayDocument.class),
        any(ReconciliationRangeDocument.class)))
        .thenAnswer(call -> commit(call.getArgument(0), call.getArgument(1), call.getArgument(2)));
    lease = new ReconciliationRangeLease(store, clock);
    dispatch = new ReconciliationRangeDispatch(store, lease, clock);
    lifecycle = new ReconciliationRangeLifecycle(lease, store, clock);
    checkpoints = new ReconciliationRangeCheckpoint(lease, checkpointStore, new ReconciliationCosmosProperties(), clock);
    reader = mock(CosmosReconciliationDailyRunReader.class);
    when(reader.read(any(LocalDate.class), any(), any())).thenAnswer(call -> {
      LocalDate day = call.getArgument(0);
      String expected = call.getArgument(2);
      var found = dailyRuns.get(day);
      if (expected != null && (found == null || !expected.equals(found.document().executionId()))) {
        throw new ReconciliationDailyRunChangedException("Previously observed daily run changed or disappeared");
      }
      return Optional.ofNullable(found);
    });
    api = mock(ReconciliationDailyApiClient.class);
    when(api.startDay(any(LocalDate.class), any())).thenAnswer(call -> {
      LocalDate day = call.getArgument(0);
      var created = daily(day, ReconciliationRunStatus.CREATED);
      dailyRuns.put(day, created);
      return reply(created);
    });
    orchestrator = configured(Duration.ofSeconds(60));
  }

  private ReconciliationRangeOrchestrator configured(Duration timeout) {
    return new ReconciliationRangeOrchestrator(lifecycle, dispatch, reader, api, checkpoints, clock, timeout);
  }

  private CosmosException cosmosError(int status) {
    var error = mock(CosmosException.class);
    when(error.getStatusCode()).thenReturn(status);
    return error;
  }

  private ReconciliationRangeSnapshot replace(
      ReconciliationRangeSnapshot current, ReconciliationRangeDocument updated) {
    if (!current.etag().equals(persisted.etag())) {
      throw cosmosError(412);
    }
    persisted = new ReconciliationRangeSnapshot(updated, "etag-" + ++writes);
    return persisted;
  }

  private ReconciliationRangeSnapshot commit(
      ReconciliationRangeSnapshot current, ReconciliationRangeDayDocument checkpoint,
      ReconciliationRangeDocument updated) {
    if (!current.etag().equals(persisted.etag()) || days.containsKey(checkpoint.id())) {
      throw new ReconciliationRangeCheckpointConflictException("Reload persisted state");
    }
    var result = replace(current, updated);
    days.put(checkpoint.id(), checkpoint);
    return result;
  }

  private ReconciliationDailyRunSnapshot daily(LocalDate day, ReconciliationRunStatus status) {
    String key = day + "__GPD";
    var run = ReconciliationRunDocument.builder().id(key).logicalRunKey(key).day(day.toString())
        .serviceTypes(SERVICES).serviceTypesKey("GPD").executionId(key + "__attempt-1")
        .status(status).scanned(10).positiveEventsFound(10).reconciliationCases(10)
        .recovered(10).payExecuted(10).completedAt(now.toString()).build();
    return new ReconciliationDailyRunSnapshot(run, "daily-etag");
  }

  private ReconciliationRunResponse reply(ReconciliationDailyRunSnapshot snapshot) {
    var run = snapshot.document();
    return new ReconciliationRunResponse(LocalDate.parse(run.day()), run.serviceTypes(),
        run.logicalRunKey(), run.executionId(), run.status());
  }

  private void acknowledgeWithoutVisibleRun() {
    var accepted = reply(daily(FIRST, ReconciliationRunStatus.CREATED));
    doAnswer(call -> accepted).when(api).startDay(any(LocalDate.class), any());
  }

  @Test
  void processesTwoDaysSequentiallyAndCompletedReplayDoesNotWrite() {
    var waiting = orchestrator.step(persisted, OWNER);
    assertThat(waiting.action()).isEqualTo(ReconciliationRangeAction.WAIT);
    assertThat(days).isEmpty();
    verify(api, times(1)).startDay(FIRST, SERVICES);
    dailyRuns.put(FIRST, daily(FIRST, ReconciliationRunStatus.DONE));
    var advanced = orchestrator.step(persisted, OWNER);
    assertThat(advanced.action()).isEqualTo(ReconciliationRangeAction.ADVANCED);
    assertThat(days).containsOnlyKeys("day__2026-09-01");
    assertThat(persisted.document().currentDay()).isEqualTo(SECOND.toString());
    verify(api, times(1)).startDay(any(LocalDate.class), any());
    assertThat(orchestrator.step(persisted, OWNER).action()).isEqualTo(ReconciliationRangeAction.WAIT);
    dailyRuns.put(SECOND, daily(SECOND, ReconciliationRunStatus.DONE));
    var finished = orchestrator.step(persisted, OWNER);
    assertThat(finished.action()).isEqualTo(ReconciliationRangeAction.COMPLETED);
    assertThat(days).hasSize(2);
    assertThat(persisted.document().completedDays()).isEqualTo(2);
    assertThat(persisted.document().ownerId()).isNull();
    verify(api, times(1)).startDay(SECOND, SERVICES);
    int beforeReplay = writes;
    assertThat(orchestrator.step(persisted, OWNER).snapshot()).isSameAs(persisted);
    assertThat(writes).isEqualTo(beforeReplay);
  }

  @Test
  void existingDoneRunIsCheckpointedWithoutCallingApi() {
    dailyRuns.put(FIRST, daily(FIRST, ReconciliationRunStatus.DONE));
    var result = orchestrator.step(persisted, OWNER);
    assertThat(result.action()).isEqualTo(ReconciliationRangeAction.ADVANCED);
    assertThat(days).hasSize(1);
    verifyNoInteractions(api);
  }

  @ParameterizedTest
  @EnumSource(value = ReconciliationRunStatus.class, names = {"CREATED", "RUNNING"})
  void existingActiveDailyRunIsObservedWithoutResubmission(ReconciliationRunStatus status) {
    dailyRuns.put(FIRST, daily(FIRST, status));
    assertThat(orchestrator.step(persisted, OWNER).action()).isEqualTo(ReconciliationRangeAction.WAIT);
    assertThat(persisted.document().currentDispatch()).containsEntry("state", "OBSERVED");
    verifyNoInteractions(api);
  }

  @Test
  void existingFailedRunStopsWithoutCallingApiEvenThoughForceFalseWouldAllowRetry() {
    dailyRuns.put(FIRST, daily(FIRST, ReconciliationRunStatus.FAILED));
    var result = orchestrator.step(persisted, OWNER);
    assertThat(result.action()).isEqualTo(ReconciliationRangeAction.FAILED);
    assertThat(persisted.document().lastError()).containsEntry("code", "DAILY_RUN_FAILED");
    assertThat(persisted.document().ownerId()).isNull();
    assertThat(days).isEmpty();
    verifyNoInteractions(api);
  }

  @Test
  void preparedIntentWithoutVisibleRunBlocksInsteadOfResubmitting() {
    persisted = dispatch.prepare(persisted, OWNER).snapshot();
    var result = orchestrator.step(persisted, OWNER);
    assertThat(result.action()).isEqualTo(ReconciliationRangeAction.BLOCKED);
    assertThat(persisted.document().lastError()).containsEntry("code", "PREPARED_RUN_NOT_FOUND");
    verifyNoInteractions(api);
  }

  @Test
  void unknownApiOutcomeWithVisibleRunContinuesWithoutSecondPost() {
    doAnswer(call -> {
      dailyRuns.put(FIRST, daily(FIRST, ReconciliationRunStatus.RUNNING));
      throw new ReconciliationDailySubmissionUnknownException("Response lost");
    }).when(api).startDay(any(LocalDate.class), any());
    assertThat(orchestrator.step(persisted, OWNER).action()).isEqualTo(ReconciliationRangeAction.WAIT);
    assertThat(orchestrator.step(persisted, OWNER).action()).isEqualTo(ReconciliationRangeAction.WAIT);
    verify(api, times(1)).startDay(FIRST, SERVICES);
  }

  @Test
  void unknownApiOutcomeWithoutVisibleRunIsPersistedAsBlocked() {
    var failure = new ReconciliationDailySubmissionUnknownException("Response lost");
    doThrow(failure).when(api).startDay(any(LocalDate.class), any());
    var result = orchestrator.step(persisted, OWNER);
    assertThat(result.action()).isEqualTo(ReconciliationRangeAction.BLOCKED);
    assertThat(persisted.document().lastError()).containsEntry("code", "SUBMISSION_UNKNOWN");
    assertThat(persisted.document().completedDays()).isZero();
    assertThat(persisted.document().leaseExpiresAt()).isNull();
    verify(api, times(1)).startDay(FIRST, SERVICES);
  }

  @ParameterizedTest
  @ValueSource(ints = {400, 403})
  void rejectedApiRequestStopsWithoutAdvancing(int status) {
    var rejected = new ReconciliationDailyApiRejectedException(status);
    doThrow(rejected).when(api).startDay(any(LocalDate.class), any());
    assertThat(orchestrator.step(persisted, OWNER).action()).isEqualTo(ReconciliationRangeAction.FAILED);
    assertThat(persisted.document().lastError()).containsEntry("code", "API_REJECTED");
    assertThat(days).isEmpty();
  }

  @Test
  void acknowledgedRunMayBecomeVisibleLaterWithoutAnotherPost() {
    acknowledgeWithoutVisibleRun();
    assertThat(orchestrator.step(persisted, OWNER).action()).isEqualTo(ReconciliationRangeAction.WAIT);
    assertThat(persisted.document().currentDispatch()).containsEntry("state", "ACKNOWLEDGED");
    assertThat(orchestrator.step(persisted, OWNER).action()).isEqualTo(ReconciliationRangeAction.WAIT);
    dailyRuns.put(FIRST, daily(FIRST, ReconciliationRunStatus.DONE));
    assertThat(orchestrator.step(persisted, OWNER).action()).isEqualTo(ReconciliationRangeAction.ADVANCED);
    verify(api, times(1)).startDay(FIRST, SERVICES);
  }

  @Test
  void differentRunAfterAcknowledgementBlocksTheRange() {
    acknowledgeWithoutVisibleRun();
    orchestrator.step(persisted, OWNER);
    var run = daily(FIRST, ReconciliationRunStatus.DONE).document().toBuilder()
        .executionId("changed-execution").build();
    dailyRuns.put(FIRST, new ReconciliationDailyRunSnapshot(run, "etag"));
    assertThat(orchestrator.step(persisted, OWNER).action()).isEqualTo(ReconciliationRangeAction.BLOCKED);
    assertThat(days).isEmpty();
    verify(api, times(1)).startDay(FIRST, SERVICES);
  }

  @Test
  void disappearedObservedRunBlocksTheRange() {
    orchestrator.step(persisted, OWNER);
    dailyRuns.clear();
    assertThat(orchestrator.step(persisted, OWNER).action()).isEqualTo(ReconciliationRangeAction.BLOCKED);
    assertThat(days).isEmpty();
    verify(api, times(1)).startDay(FIRST, SERVICES);
  }

  @Test
  void dailyTimeoutIsMeasuredFromPersistedIntentCreation() {
    acknowledgeWithoutVisibleRun();
    orchestrator.step(persisted, OWNER);
    now = now.plusSeconds(60);
    assertThat(orchestrator.step(persisted, OWNER).action()).isEqualTo(ReconciliationRangeAction.BLOCKED);
    assertThat(persisted.document().lastError()).containsEntry("code", "DAILY_TIMEOUT");
    assertThat(persisted.document().currentDispatch()).containsEntry("state", "ACKNOWLEDGED");
    verify(api, times(1)).startDay(FIRST, SERVICES);
  }

  @Test
  void newOwnerAfterCrashReusesObservedRunAndIntent() {
    orchestrator = configured(Duration.ofMinutes(10));
    orchestrator.step(persisted, OWNER);
    var originalIntent = persisted.document().currentDispatch();
    now = now.plusSeconds(121);
    String executionId = persisted.document().executionId();
    persisted = lease.acquire(executionId, OTHER, 120);
    assertThat(orchestrator.step(persisted, OTHER).action()).isEqualTo(ReconciliationRangeAction.WAIT);
    assertThat(persisted.document().currentDispatch()).isEqualTo(originalIntent);
    verify(api, times(1)).startDay(FIRST, SERVICES);
  }

  @ParameterizedTest
  @ValueSource(strings = {"technicalFailures", "payFailed"})
  void doneWithTechnicalErrorsDoesNotAdvance(String field) {
    var builder = daily(FIRST, ReconciliationRunStatus.DONE).document().toBuilder();
    if ("technicalFailures".equals(field)) {
      builder.technicalFailures(1).notRecovered(1);
    } else {
      builder.payFailed(1);
    }
    dailyRuns.put(FIRST, new ReconciliationDailyRunSnapshot(builder.build(), "etag"));
    assertThat(orchestrator.step(persisted, OWNER).action()).isEqualTo(ReconciliationRangeAction.BLOCKED);
    assertThat(persisted.document().lastError()).containsEntry("code", "INVALID_DAILY_RESULT");
    assertThat(days).isEmpty();
    verifyNoInteractions(api);
  }

  @Test
  void cosmosReadOutagePropagatesWithoutPretendingTheRunIsAbsent() {
    var failure = cosmosError(503);
    doThrow(failure).when(reader).read(any(LocalDate.class), any(), any());
    var before = persisted;
    assertThatThrownBy(() -> orchestrator.step(before, OWNER)).isSameAs(failure);
    assertThat(persisted.document().status()).isEqualTo("RUNNING");
    assertThat(persisted.document().lastError()).isNull();
    verifyNoInteractions(api);
  }

  @Test
  void malformedDailyDocumentIsPersistedAsBlocked() {
    var failure = new ReconciliationDailyRunInvalidException("Missing scanned counter");
    doThrow(failure).when(reader).read(any(LocalDate.class), any(), any());
    assertThat(orchestrator.step(persisted, OWNER).action()).isEqualTo(ReconciliationRangeAction.BLOCKED);
    assertThat(persisted.document().lastError()).containsEntry("message", "Missing scanned counter");
    verifyNoInteractions(api);
  }

  @Test
  void checkpointConflictPropagatesWithoutWritingAStopFromStaleState() {
    dailyRuns.put(FIRST, daily(FIRST, ReconciliationRunStatus.DONE));
    var failure = new ReconciliationRangeCheckpointConflictException("Reload summary");
    doThrow(failure).when(checkpointStore).commit(any(ReconciliationRangeSnapshot.class),
        any(ReconciliationRangeDayDocument.class), any(ReconciliationRangeDocument.class));
    var before = persisted;
    assertThatThrownBy(() -> orchestrator.step(before, OWNER)).isSameAs(failure);
    assertThat(persisted.document().lastError()).isNull();
    assertThat(persisted.document().completedDays()).isZero();
    verifyNoInteractions(api);
  }

  @Test
  void lostCheckpointResponseRequiresReloadWithoutRepeatingTheCompletedDay() {
    dailyRuns.put(FIRST, daily(FIRST, ReconciliationRunStatus.DONE));
    var failure = cosmosError(503);
    doAnswer(call -> {
      commit(call.getArgument(0), call.getArgument(1), call.getArgument(2));
      throw failure;
    }).when(checkpointStore).commit(any(ReconciliationRangeSnapshot.class),
        any(ReconciliationRangeDayDocument.class), any(ReconciliationRangeDocument.class));
    var before = persisted;
    assertThatThrownBy(() -> orchestrator.step(before, OWNER)).isSameAs(failure);
    assertThat(persisted.document().completedDays()).isEqualTo(1);
    assertThat(days).hasSize(1);
    String executionId = before.document().executionId();
    var reloaded = store.get(executionId);
    assertThat(orchestrator.step(reloaded, OWNER).action()).isEqualTo(ReconciliationRangeAction.WAIT);
    verify(api, times(1)).startDay(SECOND, SERVICES);
    verify(api, times(1)).startDay(any(LocalDate.class), any());
  }

  @ParameterizedTest
  @ValueSource(strings = {"COMPLETED", "FAILED", "BLOCKED", "PAUSED"})
  void completedStoppedOrPausedRangeDoesNotRestartAutomatically(String status) {
    var current = new ReconciliationRangeSnapshot(persisted.document().toBuilder()
        .status(status).ownerId(null).leaseExpiresAt(null).build(), persisted.etag());
    var result = orchestrator.step(current, OWNER);
    assertThat(result.action()).isEqualTo(ReconciliationRangeAction.valueOf(status));
    assertThat(result.snapshot()).isSameAs(current);
    verifyNoInteractions(store, reader, api, checkpointStore);
  }

  @Test
  void staleSnapshotCannotStartOrAdvanceAnyDay() {
    var stale = persisted;
    lease.renew(stale, OWNER, 120);
    assertThatThrownBy(() -> orchestrator.step(stale, OWNER))
        .isInstanceOf(ReconciliationRangeLeaseLostException.class);
    verifyNoInteractions(reader, api, checkpointStore);
  }

  @Test
  void expiredOwnerCannotStartAnyDay() {
    var expired = persisted;
    now = now.plusSeconds(120);
    assertThatThrownBy(() -> orchestrator.step(expired, OWNER))
        .isInstanceOf(ReconciliationRangeLeaseLostException.class);
    verifyNoInteractions(reader, api, checkpointStore);
  }

  @Test
  void invalidPersistedIntentIsBlockedInsteadOfReset() {
    var document = persisted.document().toBuilder().currentDispatch(Map.of()).build();
    persisted = new ReconciliationRangeSnapshot(document, persisted.etag());
    assertThat(orchestrator.step(persisted, OWNER).action()).isEqualTo(ReconciliationRangeAction.BLOCKED);
    verifyNoInteractions(api);
  }

  @Test
  void invalidIntentCreationTimeIsBlockedWithoutAnotherPost() {
    acknowledgeWithoutVisibleRun();
    orchestrator.step(persisted, OWNER);
    var intent = new LinkedHashMap<>(persisted.document().currentDispatch());
    intent.put("createdAt", "invalid-time");
    persisted = new ReconciliationRangeSnapshot(persisted.document().toBuilder()
        .currentDispatch(intent).build(), persisted.etag());
    assertThat(orchestrator.step(persisted, OWNER).action()).isEqualTo(ReconciliationRangeAction.BLOCKED);
    verify(api, times(1)).startDay(FIRST, SERVICES);
  }

  @Test
  void invalidDailyTimeoutIsRejected() {
    var zero = Duration.ZERO;
    var negative = Duration.ofSeconds(-1);
    assertThatThrownBy(() -> configured(null)).isInstanceOf(IllegalArgumentException.class);
    assertThatThrownBy(() -> configured(zero)).isInstanceOf(IllegalArgumentException.class);
    assertThatThrownBy(() -> configured(negative)).isInstanceOf(IllegalArgumentException.class);
  }
}
