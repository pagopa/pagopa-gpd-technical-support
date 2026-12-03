package it.gov.pagopa.gpd.technicalsupport.worker;

import static org.assertj.core.api.Assertions.assertThat;

import it.gov.pagopa.gpd.technicalsupport.service.reconciliation.ReconciliationRangeStopSignal;
import java.time.Duration;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.Test;

class ReconciliationRangeWorkerShutdownTest {
  @Test
  void requestsStopAndWaitsForWorkerAndContextToFinish() throws Exception {
    var signal = new ReconciliationRangeStopSignal();
    var shutdown = new ReconciliationRangeWorkerShutdown(signal, Duration.ofSeconds(5));
    var executor = Executors.newSingleThreadExecutor();
    try {
      var waiting = executor.submit(shutdown::requestStopAndAwait);
      assertThat(signal.await(Duration.ofSeconds(2))).isTrue();
      assertThat(waiting.isDone()).isFalse();
      shutdown.finished();
      waiting.get(2, TimeUnit.SECONDS);
    } finally {
      shutdown.finished();
      executor.shutdownNow();
    }
  }

  @Test
  void alreadyFinishedWorkerDoesNotBlockShutdown() {
    var signal = new ReconciliationRangeStopSignal();
    var shutdown = new ReconciliationRangeWorkerShutdown(signal, Duration.ofSeconds(30));
    shutdown.finished();
    shutdown.requestStopAndAwait();
    assertThat(signal.isStopRequested()).isTrue();
  }

  @Test
  void graceExpirationDoesNotWaitForever() {
    var signal = new ReconciliationRangeStopSignal();
    var shutdown = new ReconciliationRangeWorkerShutdown(signal, Duration.ofMillis(1));
    shutdown.requestStopAndAwait();
    assertThat(signal.isStopRequested()).isTrue();
  }

  @Test
  void interruptedShutdownRestoresTheInterruptFlag() {
    var signal = new ReconciliationRangeStopSignal();
    var shutdown = new ReconciliationRangeWorkerShutdown(signal, Duration.ofSeconds(30));
    Thread.currentThread().interrupt();
    try {
      shutdown.requestStopAndAwait();
      assertThat(signal.isStopRequested()).isTrue();
      assertThat(Thread.currentThread().isInterrupted()).isTrue();
    } finally {
      Thread.interrupted();
    }
  }
}
