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
import it.gov.pagopa.gpd.technicalsupport.exception.ReconciliationRangeLeaseBusyException;
import it.gov.pagopa.gpd.technicalsupport.exception.ReconciliationRangeLeaseLostException;
import it.gov.pagopa.gpd.technicalsupport.model.reconciliation.ReconciliationRangeAction;
import it.gov.pagopa.gpd.technicalsupport.model.reconciliation.ReconciliationRangeSnapshot;
import it.gov.pagopa.gpd.technicalsupport.model.reconciliation.ReconciliationRangeStepResult;
import it.gov.pagopa.gpd.technicalsupport.model.reconciliation.cosmos.ReconciliationRangeDocument;
import it.gov.pagopa.gpd.technicalsupport.service.reconciliation.store.cosmos.CosmosReconciliationRangeStore;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.Arrays;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.mockito.ArgumentCaptor;

class ReconciliationRangeWorkerTest {
  private static final String EXECUTION = "2ec4a982-9faa-4a24-a794-fc28c385ea56";
  private static final UUID OWNER = UUID.fromString("c3875b73-5aeb-4b6d-a3c1-a5ad38033bb9");
  private static final UUID OTHER = UUID.fromString("f211d754-912c-41e1-9797-99a039a955de");
  private static final Instant NOW = Instant.parse("2026-11-27T09:00:00Z");
  private CosmosReconciliationRangeStore store;
  private ReconciliationRangeLease lease;
  private ReconciliationRangeOrchestrator orchestrator;
  private ReconciliationRangeWorker worker;
  private ReconciliationRangeStopSignal stop;
  private ReconciliationRangeSnapshot persisted;
  private int writes;
  private boolean interruptedDuringLastWrite;

  @BeforeEach
  void setUp() {
    var document = ReconciliationRangeDocument.builder().id("summary").documentType("RANGE")
        .schemaVersion(1).executionId(EXECUTION).status("CREATED")
        .from("2026-09-01").to("2026-09-02").currentDay("2026-09-01")
        .totalDays(2).completedDays(0).remainingDays(2).build();
    persisted = new ReconciliationRangeSnapshot(document, "etag-0");
    store = mock(CosmosReconciliationRangeStore.class);
    when(store.get(EXECUTION)).thenAnswer(call -> persisted);
    when(store.replace(any(ReconciliationRangeSnapshot.class), any(ReconciliationRangeDocument.class)))
        .thenAnswer(call -> replace(call.getArgument(0), call.getArgument(1)));
    lease = new ReconciliationRangeLease(store, Clock.fixed(NOW, ZoneOffset.UTC));
    orchestrator = mock(ReconciliationRangeOrchestrator.class);
    when(orchestrator.step(any(ReconciliationRangeSnapshot.class), any(UUID.class)))
        .thenAnswer(call -> perform(call.getArgument(0), ReconciliationRangeAction.COMPLETED));
    stop = mock(ReconciliationRangeStopSignal.class);
    worker = new ReconciliationRangeWorker(store, lease, orchestrator, Duration.ofSeconds(5));
  }

  private ReconciliationRangeSnapshot replace(
      ReconciliationRangeSnapshot before, ReconciliationRangeDocument updated) {
    interruptedDuringLastWrite = Thread.currentThread().isInterrupted();
    if (!before.etag().equals(persisted.etag())) {
      throw new ReconciliationRangeLeaseLostException("Stale test snapshot");
    }
    persisted = new ReconciliationRangeSnapshot(updated, "etag-" + ++writes);
    return persisted;
  }

  private ReconciliationRangeStepResult perform(
      ReconciliationRangeSnapshot before, ReconciliationRangeAction action) {
    var builder = before.document().toBuilder();
    if (action == ReconciliationRangeAction.ADVANCED) {
      builder.completedDays(1).remainingDays(1).currentDay("2026-09-02");
    } else if (action == ReconciliationRangeAction.COMPLETED) {
      builder.completedDays(2).remainingDays(0).currentDay(null)
          .status(action.name()).ownerId(null).leaseExpiresAt(null);
    }
    return new ReconciliationRangeStepResult(replace(before, builder.build()), action);
  }

  @Test
  void acquiresLeaseBeforeCallingOrchestrator() {
    var result = worker.run(EXECUTION, OWNER, stop);
    assertThat(result.action()).isEqualTo(ReconciliationRangeAction.COMPLETED);
    var capture = ArgumentCaptor.forClass(ReconciliationRangeSnapshot.class);
    verify(orchestrator).step(capture.capture(), any(UUID.class));
    assertThat(capture.getValue().document().ownerId()).isEqualTo(OWNER.toString());
    assertThat(capture.getValue().document().status()).isEqualTo("RUNNING");
  }

  @Test
  void pollsOnlyAfterWaitAndAlwaysPassesTheLatestSnapshot() throws InterruptedException {
    var calls = new AtomicInteger();
    doAnswer(call -> {
      var action = switch (calls.getAndIncrement()) {
        case 0 -> ReconciliationRangeAction.WAIT;
        case 1 -> ReconciliationRangeAction.ADVANCED;
        default -> ReconciliationRangeAction.COMPLETED;
      };
      return perform(call.getArgument(0), action);
    }).when(orchestrator).step(any(ReconciliationRangeSnapshot.class), any(UUID.class));
    var result = worker.run(EXECUTION, OWNER, stop);
    assertThat(result.action()).isEqualTo(ReconciliationRangeAction.COMPLETED);
    assertThat(result.snapshot().document().completedDays()).isEqualTo(2);
    verify(stop, times(1)).await(Duration.ofSeconds(5));
    verify(orchestrator, times(3)).step(any(ReconciliationRangeSnapshot.class), any(UUID.class));
  }

  @ParameterizedTest
  @ValueSource(strings = {"COMPLETED", "FAILED", "BLOCKED", "PAUSED"})
  void terminalRangeReturnsWithoutAcquiringOrExecuting(String status) {
    persisted = new ReconciliationRangeSnapshot(persisted.document().toBuilder().status(status).build(), persisted.etag());
    var result = worker.run(EXECUTION, OWNER, stop);
    assertThat(result.action()).isEqualTo(ReconciliationRangeAction.valueOf(status));
    assertThat(writes).isZero();
    verifyNoInteractions(orchestrator);
  }

  @Test
  void stopBeforeAcquisitionDoesNotWrite() {
    when(stop.isStopRequested()).thenReturn(true);
    var result = worker.run(EXECUTION, OWNER, stop);
    assertThat(result.action()).isEqualTo(ReconciliationRangeAction.STOPPED);
    assertThat(writes).isZero();
    verifyNoInteractions(orchestrator);
  }

  @Test
  void cooperativeStopReleasesTheLatestSnapshotAndKeepsRangeResumable() {
    var requested = new ReconciliationRangeStopSignal();
    doAnswer(call -> {
      var result = perform(call.getArgument(0), ReconciliationRangeAction.WAIT);
      requested.requestStop();
      return result;
    }).when(orchestrator).step(any(ReconciliationRangeSnapshot.class), any(UUID.class));
    var result = worker.run(EXECUTION, OWNER, requested);
    assertThat(result.action()).isEqualTo(ReconciliationRangeAction.STOPPED);
    assertThat(result.snapshot().document().status()).isEqualTo("RUNNING");
    assertThat(result.snapshot().document().ownerId()).isNull();
    assertThat(result.snapshot().document().leaseExpiresAt()).isNull();
    assertThat(result.snapshot().document().completedDays()).isZero();
    verify(orchestrator, times(1)).step(any(ReconciliationRangeSnapshot.class), any(UUID.class));
  }

  @Test
  void activeOwnerPreventsAnotherWorkerFromStarting() {
    persisted = new ReconciliationRangeSnapshot(persisted.document().toBuilder().status("RUNNING")
        .ownerId(OTHER.toString()).leaseExpiresAt(NOW.plusSeconds(120).toString()).build(), persisted.etag());
    assertThatThrownBy(() -> worker.run(EXECUTION, OWNER, stop))
        .isInstanceOf(ReconciliationRangeLeaseBusyException.class);
    assertThat(writes).isZero();
    verifyNoInteractions(orchestrator);
  }

  @Test
  void expiredLeaseCanBeAcquiredWithoutResettingProgress() {
    persisted = new ReconciliationRangeSnapshot(persisted.document().toBuilder().status("RUNNING")
        .ownerId(OTHER.toString()).leaseExpiresAt(NOW.minusSeconds(1).toString())
        .completedDays(1).remainingDays(1).currentDay("2026-09-02").build(), persisted.etag());
    worker.run(EXECUTION, OWNER, stop);
    var capture = ArgumentCaptor.forClass(ReconciliationRangeSnapshot.class);
    verify(orchestrator).step(capture.capture(), any(UUID.class));
    assertThat(capture.getValue().document().completedDays()).isEqualTo(1);
    assertThat(capture.getValue().document().currentDay()).isEqualTo("2026-09-02");
  }

  @Test
  void failedStepIsNotRetriedOrReleasedFromAnOutdatedSnapshot() {
    var failure = new IllegalStateException("Response lost after a possible commit");
    doThrow(failure).when(orchestrator).step(any(ReconciliationRangeSnapshot.class), any(UUID.class));
    assertThatThrownBy(() -> worker.run(EXECUTION, OWNER, stop)).isSameAs(failure);
    assertThat(writes).isEqualTo(1);
    verify(orchestrator, times(1)).step(any(ReconciliationRangeSnapshot.class), any(UUID.class));
    assertThat(persisted.document().ownerId()).isEqualTo(OWNER.toString());
  }

  @Test
  void lostOwnershipDoesNotOverwriteTheNewOwner() {
    doAnswer(call -> {
      var current = persisted;
      replace(current, current.document().toBuilder().ownerId(OTHER.toString()).build());
      throw new ReconciliationRangeLeaseLostException("Another owner acquired the range");
    }).when(orchestrator).step(any(ReconciliationRangeSnapshot.class), any(UUID.class));
    assertThatThrownBy(() -> worker.run(EXECUTION, OWNER, stop))
        .isInstanceOf(ReconciliationRangeLeaseLostException.class);
    assertThat(persisted.document().ownerId()).isEqualTo(OTHER.toString());
    assertThat(writes).isEqualTo(2);
  }

  @Test
  void interruptionWhileWaitingReleasesOwnershipAndRestoresInterruptFlag() throws InterruptedException {
    var failure = new InterruptedException("Stop requested");
    doAnswer(call -> perform(call.getArgument(0), ReconciliationRangeAction.WAIT))
        .when(orchestrator).step(any(ReconciliationRangeSnapshot.class), any(UUID.class));
    doThrow(failure).when(stop).await(any(Duration.class));
    try {
      var result = worker.run(EXECUTION, OWNER, stop);
      assertThat(result.action()).isEqualTo(ReconciliationRangeAction.STOPPED);
      assertThat(result.snapshot().document().ownerId()).isNull();
      assertThat(interruptedDuringLastWrite).isFalse();
      assertThat(Thread.currentThread().isInterrupted()).isTrue();
    } finally {
      Thread.interrupted();
    }
  }

  @Test
  void releaseFailureIsNotReportedAsSuccessfulStop() {
    var requested = new ReconciliationRangeStopSignal();
    var failure = mock(CosmosException.class);
    when(failure.getStatusCode()).thenReturn(503);
    doAnswer(call -> {
      var result = perform(call.getArgument(0), ReconciliationRangeAction.WAIT);
      requested.requestStop();
      doThrow(failure).when(store).replace(any(ReconciliationRangeSnapshot.class), any(ReconciliationRangeDocument.class));
      return result;
    }).when(orchestrator).step(any(ReconciliationRangeSnapshot.class), any(UUID.class));
    assertThatThrownBy(() -> worker.run(EXECUTION, OWNER, requested)).isSameAs(failure);
    assertThat(persisted.document().ownerId()).isEqualTo(OWNER.toString());
  }

  @Test
  void invalidStepActionStopsWithAnError() {
    doAnswer(call -> new ReconciliationRangeStepResult(call.getArgument(0), ReconciliationRangeAction.STOPPED))
        .when(orchestrator).step(any(ReconciliationRangeSnapshot.class), any(UUID.class));
    assertThatThrownBy(() -> worker.run(EXECUTION, OWNER, stop))
        .isInstanceOf(IllegalStateException.class).hasMessageContaining("Unexpected range action");
  }

  @Test
  void invalidPollingIntervalsAreRejected() {
    var intervals = Arrays.asList(null, Duration.ZERO, Duration.ofMillis(500), Duration.ofSeconds(31));
    for (var interval : intervals) {
      assertThatThrownBy(() -> new ReconciliationRangeWorker(store, lease, orchestrator, interval))
          .isInstanceOf(IllegalArgumentException.class);
    }
    verifyNoInteractions(store, orchestrator);
  }
}
