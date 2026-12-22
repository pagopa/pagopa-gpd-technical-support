package it.gov.pagopa.gpd.technicalsupport.worker;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.inOrder;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

import it.gov.pagopa.gpd.technicalsupport.exception.ReconciliationRangeLeaseBusyException;
import it.gov.pagopa.gpd.technicalsupport.exception.ReconciliationRangeLeaseLostException;
import it.gov.pagopa.gpd.technicalsupport.model.reconciliation.ReconciliationRangeAction;
import it.gov.pagopa.gpd.technicalsupport.model.reconciliation.ReconciliationRangeSnapshot;
import it.gov.pagopa.gpd.technicalsupport.model.reconciliation.ReconciliationRangeStepResult;
import it.gov.pagopa.gpd.technicalsupport.model.reconciliation.cosmos.ReconciliationRangeDocument;
import it.gov.pagopa.gpd.technicalsupport.service.reconciliation.ReconciliationRangeStopSignal;
import it.gov.pagopa.gpd.technicalsupport.service.reconciliation.ReconciliationRangeWorker;
import it.gov.pagopa.gpd.technicalsupport.service.reconciliation.reader.CosmosReconciliationRangeDiscovery;
import it.gov.pagopa.gpd.technicalsupport.service.reconciliation.store.cosmos.CosmosReconciliationRangeStore;
import java.time.Duration;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;

class ReconciliationRangeDispatcherTest {

  private static final String FIRST =
      "2ec4a982-9faa-4a24-a794-fc28c385ea56";
  private static final String SECOND =
      "3c51d184-623f-4fef-81da-bdc1de71b343";
  private static final Duration INTERVAL = Duration.ofSeconds(1);

  private CosmosReconciliationRangeDiscovery discovery;
  private CosmosReconciliationRangeStore store;
  private ReconciliationRangeWorker worker;
  private ReconciliationRangeStopSignal stop;
  private ReconciliationRangeDispatcher dispatcher;

  @BeforeEach
  void setUp() {
    discovery = mock(CosmosReconciliationRangeDiscovery.class);
    store = mock(CosmosReconciliationRangeStore.class);
    worker = mock(ReconciliationRangeWorker.class);
    stop = mock(ReconciliationRangeStopSignal.class);

    dispatcher = new ReconciliationRangeDispatcher(
        "dev", discovery, store, worker, INTERVAL, 10);
  }

  private ReconciliationRangeSnapshot snapshot(
      String executionId, String environment) {

    return new ReconciliationRangeSnapshot(
        ReconciliationRangeDocument.builder()
            .executionId(executionId)
            .environment(environment)
            .build(),
        "etag");
  }

  private void candidates(String... ids) {
    when(discovery.readPage("dev", null, 10))
        .thenReturn(new CosmosReconciliationRangeDiscovery.Page(
            List.of(ids), null));

    for (String id : ids) {
      when(store.get(id)).thenReturn(snapshot(id, "dev"));
    }
  }

  private void outcome(String id, ReconciliationRangeAction action) {
    when(worker.run(eq(id), any(UUID.class), eq(stop)))
        .thenReturn(new ReconciliationRangeStepResult(
            snapshot(id, "dev"), action));
  }

  @ParameterizedTest
  @EnumSource(
      value = ReconciliationRangeAction.class,
      names = {"COMPLETED", "FAILED", "BLOCKED", "PAUSED"})
  void executesCandidatesSequentiallyAfterTerminalOutcome(
      ReconciliationRangeAction action) throws InterruptedException {

    candidates(FIRST, SECOND);
    outcome(FIRST, action);
    outcome(SECOND, ReconciliationRangeAction.COMPLETED);
    when(stop.await(INTERVAL)).thenReturn(true);

    dispatcher.run(stop);

    var order = inOrder(worker);
    order.verify(worker).run(eq(FIRST), any(UUID.class), eq(stop));
    order.verify(worker).run(eq(SECOND), any(UUID.class), eq(stop));
  }

  @Test
  void continuesAfterBusyOrLostLease() throws InterruptedException {
    candidates(FIRST, SECOND);

    when(worker.run(eq(FIRST), any(UUID.class), eq(stop)))
        .thenThrow(new ReconciliationRangeLeaseBusyException("busy"));
    when(worker.run(eq(SECOND), any(UUID.class), eq(stop)))
        .thenThrow(new ReconciliationRangeLeaseLostException("lost"));

    when(stop.await(INTERVAL)).thenReturn(true);

    dispatcher.run(stop);

    verify(worker).run(eq(SECOND), any(UUID.class), eq(stop));
    verify(stop).await(INTERVAL);
  }

  @Test
  void advancesPastEmptyPageThenStartsANewScan()
      throws InterruptedException {

    when(discovery.readPage("dev", null, 10))
        .thenReturn(new CosmosReconciliationRangeDiscovery.Page(
            List.of(), "next"));
    when(discovery.readPage("dev", "next", 10))
        .thenReturn(new CosmosReconciliationRangeDiscovery.Page(
            List.of(), null));

    when(stop.await(INTERVAL)).thenReturn(false, false, true);

    dispatcher.run(stop);

    var order = inOrder(discovery);
    order.verify(discovery).readPage("dev", null, 10);
    order.verify(discovery).readPage("dev", "next", 10);
    order.verify(discovery).readPage("dev", null, 10);

    verifyNoInteractions(worker, store);
  }

  @Test
  void stopsBeforeReadingWhenAlreadyRequested() {
    when(stop.isStopRequested()).thenReturn(true);

    dispatcher.run(stop);

    verifyNoInteractions(discovery, store, worker);
  }

  @Test
  void stoppedWorkerPreventsStartingTheNextCandidate() {
    candidates(FIRST, SECOND);
    outcome(FIRST, ReconciliationRangeAction.STOPPED);

    dispatcher.run(stop);

    verify(store).get(FIRST);
    verify(worker).run(eq(FIRST), any(UUID.class), eq(stop));
    verify(store, never()).get(SECOND);
  }

  @Test
  void rejectsEnvironmentMismatchBeforeRunningWorker() {
    candidates(FIRST);
    when(store.get(FIRST)).thenReturn(snapshot(FIRST, "uat"));

    assertThatThrownBy(() -> dispatcher.run(stop))
        .isInstanceOf(IllegalStateException.class);

    verifyNoInteractions(worker);
  }

  @Test
  void propagatesUnexpectedWorkerFailureWithoutRetrying() {
    candidates(FIRST);
    var failure = new IllegalStateException("persistence failed");

    when(worker.run(eq(FIRST), any(UUID.class), eq(stop)))
        .thenThrow(failure);

    assertThatThrownBy(() -> dispatcher.run(stop))
        .isSameAs(failure);

    verify(worker).run(eq(FIRST), any(UUID.class), eq(stop));
  }

  @Test
  void propagatesDiscoveryFailure() {
    var failure = new IllegalStateException("Cosmos unavailable");

    when(discovery.readPage("dev", null, 10)).thenThrow(failure);

    assertThatThrownBy(() -> dispatcher.run(stop))
        .isSameAs(failure);

    verifyNoInteractions(store, worker);
  }

  @Test
  void restoresInterruptFlagWhenWaitingIsInterrupted()
      throws InterruptedException {

    when(discovery.readPage("dev", null, 10))
        .thenReturn(new CosmosReconciliationRangeDiscovery.Page(
            List.of(), null));

    when(stop.await(INTERVAL))
        .thenThrow(new InterruptedException("stop"));

    try {
      dispatcher.run(stop);
    } finally {
      assertThat(Thread.interrupted()).isTrue();
    }
  }
}