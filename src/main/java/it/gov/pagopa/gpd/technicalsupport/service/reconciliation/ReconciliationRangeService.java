package it.gov.pagopa.gpd.technicalsupport.service.reconciliation;

import it.gov.pagopa.gpd.technicalsupport.exception.AppException;
import it.gov.pagopa.gpd.technicalsupport.model.reconciliation.ReconciliationRangeRequest;
import it.gov.pagopa.gpd.technicalsupport.model.reconciliation.ReconciliationRangeResponse;
import it.gov.pagopa.gpd.technicalsupport.service.reconciliation.store.cosmos.CosmosReconciliationRangeStore;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;

@Service
@ConditionalOnProperty(prefix = "reconciliation.cosmos", name = "enabled", havingValue = "true")
public class ReconciliationRangeService {
  private final CosmosReconciliationRangeStore store;
  private final String environment;

  public ReconciliationRangeService(
      CosmosReconciliationRangeStore store,
      @Value("${info.properties.environment}") String environment) {
    this.store = store;
    this.environment = environment;
  }

  /** Persist first: the persistent worker discovers the range independently of the HTTP request. */
  public ReconciliationRangeResponse create(
      String idempotencyKey, ReconciliationRangeRequest request) {
    return ReconciliationRangeResponse.fromDocument(
        store.createOrRead(environment, idempotencyKey, request).document());
  }

  public ReconciliationRangeResponse get(String executionId) {
    var document = store.get(executionId).document();
    if (!environment.equals(document.environment())) {
      throw new AppException(HttpStatus.NOT_FOUND, "Not Found", "Range execution not found");
    }
    return ReconciliationRangeResponse.fromDocument(document);
  }
}
