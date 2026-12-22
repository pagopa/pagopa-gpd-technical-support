package it.gov.pagopa.gpd.technicalsupport.service.reconciliation;

import java.time.Duration;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;

/** Cooperatively wakes a waiting worker; does not cancel a daily run already submitted. */
public final class ReconciliationRangeStopSignal {
  private final CountDownLatch requested = new CountDownLatch(1);

  public void requestStop() {
    requested.countDown();
  }

  public boolean isStopRequested() {
    return requested.getCount() == 0;
  }

  public boolean await(Duration interval) throws InterruptedException {
    return requested.await(interval.toNanos(), TimeUnit.NANOSECONDS);
  }
}
