package it.gov.pagopa.gpd.technicalsupport.service.reconciliation;

import static org.assertj.core.api.Assertions.assertThat;

import java.time.Duration;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.Test;

class ReconciliationRangeStopSignalTest {
  @Test
  void newSignalDoesNotRequestStop() {
    assertThat(new ReconciliationRangeStopSignal().isStopRequested()).isFalse();
  }

  @Test
  void requestedStopIsIdempotentAndDoesNotWait() throws InterruptedException {
    var signal = new ReconciliationRangeStopSignal();
    signal.requestStop();
    signal.requestStop();
    assertThat(signal.isStopRequested()).isTrue();
    assertThat(signal.await(Duration.ofSeconds(30))).isTrue();
  }

  @Test
  void requestWakesAWaitingWorker() throws Exception {
    var signal = new ReconciliationRangeStopSignal();
    var entered = new CountDownLatch(1);
    var executor = Executors.newSingleThreadExecutor();
    try {
      var waiting = executor.submit(() -> {
        entered.countDown();
        return signal.await(Duration.ofSeconds(30));
      });
      assertThat(entered.await(2, TimeUnit.SECONDS)).isTrue();
      signal.requestStop();
      assertThat(waiting.get(2, TimeUnit.SECONDS)).isTrue();
    } finally {
      signal.requestStop();
      executor.shutdownNow();
    }
  }
}
