package it.gov.pagopa.gpd.technicalsupport.worker;

import it.gov.pagopa.gpd.technicalsupport.service.reconciliation.ReconciliationRangeStopSignal;
import java.time.Duration;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import lombok.extern.slf4j.Slf4j;

/** Keeps the JVM shutdown hook alive while the worker releases its lease and closes its context. */
@Slf4j
final class ReconciliationRangeWorkerShutdown {
  private final ReconciliationRangeStopSignal stop;
  private final Duration grace;
  private final CountDownLatch finished = new CountDownLatch(1);

  ReconciliationRangeWorkerShutdown(ReconciliationRangeStopSignal stop, Duration grace) {
    this.stop = stop;
    this.grace = grace;
  }

  void requestStopAndAwait() {
    stop.requestStop();
    try {
      if (!finished.await(grace.toNanos(), TimeUnit.NANOSECONDS)) {
        log.warn("Range worker shutdown grace expired; ownership will expire through the persisted lease");
      }
    } catch (InterruptedException error) {
      Thread.currentThread().interrupt();
    }
  }

  void finished() {
    finished.countDown();
  }
}
