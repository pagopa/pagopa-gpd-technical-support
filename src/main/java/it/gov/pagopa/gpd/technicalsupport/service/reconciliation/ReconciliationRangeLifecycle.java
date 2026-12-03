package it.gov.pagopa.gpd.technicalsupport.service.reconciliation;

import com.azure.cosmos.CosmosException;
import it.gov.pagopa.gpd.technicalsupport.exception.ReconciliationRangeLeaseLostException;
import it.gov.pagopa.gpd.technicalsupport.model.reconciliation.ReconciliationRangeAction;
import it.gov.pagopa.gpd.technicalsupport.model.reconciliation.ReconciliationRangeSnapshot;
import it.gov.pagopa.gpd.technicalsupport.service.reconciliation.store.cosmos.CosmosReconciliationRangeStore;
import java.time.Clock;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.UUID;
import lombok.RequiredArgsConstructor;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.stereotype.Service;

@Service
@RequiredArgsConstructor
@ConditionalOnProperty(prefix = "reconciliation.cosmos", name = "enabled", havingValue = "true")
public class ReconciliationRangeLifecycle {
  private final ReconciliationRangeLease lease;
  private final CosmosReconciliationRangeStore store;
  private final Clock clock;

  public ReconciliationRangeSnapshot renew(ReconciliationRangeSnapshot current, UUID ownerId) {
    return lease.renew(current, ownerId, ReconciliationRangeLease.DEFAULT_LEASE_SECONDS);
  }

  public void assertOwned(ReconciliationRangeSnapshot current, UUID ownerId) {
    lease.assertOwned(current, ownerId);
  }

  public ReconciliationRangeSnapshot halt(
      ReconciliationRangeSnapshot current, UUID ownerId, ReconciliationRangeAction action,
      String code, String message) {
    if (action != ReconciliationRangeAction.BLOCKED && action != ReconciliationRangeAction.FAILED) {
      throw new IllegalArgumentException("Only FAILED and BLOCKED stops are supported");
    }
    if (code == null || code.isBlank() || message == null || message.isBlank()) {
      throw new IllegalArgumentException("Stop requires an error code and message");
    }
    lease.assertOwned(current, ownerId);
    String now = clock.instant().toString();
    Map<String, Object> error = new LinkedHashMap<>();
    error.put("code", code);
    error.put("message", message);
    error.put("day", current.document().currentDay());
    error.put("at", now);
    var updated = current.document().toBuilder().status(action.name())
        .ownerId(null).leaseExpiresAt(null).updatedAt(now).lastError(error).build();
    lease.assertOwned(current, ownerId);
    try {
      return store.replace(current, updated);
    } catch (CosmosException failure) {
      if (failure.getStatusCode() == 412) {
        throw new ReconciliationRangeLeaseLostException("Stop snapshot changed; reload persisted state", failure);
      }
      throw failure;
    }
  }
}
