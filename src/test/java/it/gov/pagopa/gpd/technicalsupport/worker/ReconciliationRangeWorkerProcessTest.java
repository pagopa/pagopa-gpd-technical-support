package it.gov.pagopa.gpd.technicalsupport.worker;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.doReturn;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.times;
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
import it.gov.pagopa.gpd.technicalsupport.service.reconciliation.store.cosmos.CosmosReconciliationRangeStore;
import java.util.UUID;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.mockito.ArgumentCaptor;

class ReconciliationRangeWorkerProcessTest {
  private static final UUID EXECUTION = UUID.fromString("2ec4a982-9faa-4a24-a794-fc28c385ea56");
  private CosmosReconciliationRangeStore store;
  private ReconciliationRangeWorker worker;
  private ReconciliationRangeWorkerProcess process;
  private ReconciliationRangeSnapshot snapshot;
  private ReconciliationRangeStopSignal signal;

  @BeforeEach
  void setUp() {
    var properties = new ReconciliationRangeWorkerProperties();
    properties.setExecutionId(EXECUTION);
    properties.setEnvironment("dev");
    store = mock(CosmosReconciliationRangeStore.class);
    worker = mock(ReconciliationRangeWorker.class);
    signal = new ReconciliationRangeStopSignal();
    snapshot = new ReconciliationRangeSnapshot(ReconciliationRangeDocument.builder()
        .id("summary").executionId(EXECUTION.toString()).environment("dev")
        .completedDays(2).remainingDays(0).build(), "etag");
    when(store.get(EXECUTION.toString())).thenReturn(snapshot);
    process = new ReconciliationRangeWorkerProcess(properties, store, worker);
  }

  @ParameterizedTest
  @CsvSource({"COMPLETED,0", "BLOCKED,2", "FAILED,3", "PAUSED,6", "STOPPED,130", "WAIT,1", "ADVANCED,1"})
  void mapsWorkerOutcomesToProcessExitCodes(ReconciliationRangeAction action, int code) {
    var result = new ReconciliationRangeStepResult(snapshot, action);
    doReturn(result).when(worker).run(eq(EXECUTION.toString()), any(UUID.class), eq(signal));
    assertThat(process.execute(signal)).isEqualTo(code);
  }

  @Test
  void generatesANewOwnerForEveryProcessExecution() {
    var result = new ReconciliationRangeStepResult(snapshot, ReconciliationRangeAction.COMPLETED);
    doReturn(result).when(worker).run(eq(EXECUTION.toString()), any(UUID.class), eq(signal));
    process.execute(signal);
    process.execute(signal);
    var owners = ArgumentCaptor.forClass(UUID.class);
    verify(worker, times(2)).run(eq(EXECUTION.toString()), owners.capture(), eq(signal));
    assertThat(owners.getAllValues()).doesNotContainNull();
    assertThat(owners.getAllValues().get(0)).isNotEqualTo(owners.getAllValues().get(1));
  }

  @Test
  void mismatchedEnvironmentDoesNotStartTheWorker() {
    var other = new ReconciliationRangeSnapshot(snapshot.document().toBuilder().environment("uat").build(), "etag");
    doReturn(other).when(store).get(EXECUTION.toString());
    assertThat(process.execute(signal)).isEqualTo(1);
    verifyNoInteractions(worker);
  }

  @Test
  void busyLeaseReturnsADistinctExitCode() {
    var failure = new ReconciliationRangeLeaseBusyException("Active owner");
    doThrow(failure).when(worker).run(eq(EXECUTION.toString()), any(UUID.class), eq(signal));
    assertThat(process.execute(signal)).isEqualTo(4);
  }

  @Test
  void lostLeaseReturnsADistinctExitCode() {
    var failure = new ReconciliationRangeLeaseLostException("Owner lost");
    doThrow(failure).when(worker).run(eq(EXECUTION.toString()), any(UUID.class), eq(signal));
    assertThat(process.execute(signal)).isEqualTo(5);
  }

  @Test
  void readFailureReturnsErrorWithoutStartingWorker() {
    var failure = new IllegalStateException("Cosmos unavailable");
    doThrow(failure).when(store).get(EXECUTION.toString());
    assertThat(process.execute(signal)).isEqualTo(1);
    verifyNoInteractions(worker);
  }

  @Test
  void workerFailureDoesNotBecomeACompletedProcess() {
    var failure = new IllegalStateException("Checkpoint response lost");
    doThrow(failure).when(worker).run(eq(EXECUTION.toString()), any(UUID.class), eq(signal));
    assertThat(process.execute(signal)).isEqualTo(1);
  }

  @Test
  void onlyTheExplicitArgumentSelectsWorkerMode() {
    String flag = ReconciliationRangeWorkerLauncher.MODE_ARGUMENT;
    assertThat(ReconciliationRangeWorkerLauncher.isWorkerMode(new String[] {flag})).isTrue();
    assertThat(ReconciliationRangeWorkerLauncher.isWorkerMode(new String[] {flag, "--other=value"})).isTrue();
    assertThat(ReconciliationRangeWorkerLauncher.isWorkerMode(new String[0])).isFalse();
    assertThat(ReconciliationRangeWorkerLauncher.isWorkerMode(new String[] {flag + "=false"})).isFalse();
    assertThat(ReconciliationRangeWorkerLauncher.isWorkerMode(null)).isFalse();
  }
}
