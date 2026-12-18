package it.gov.pagopa.gpd.technicalsupport.service.reconciliation;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoMoreInteractions;
import static org.mockito.Mockito.when;

import it.gov.pagopa.gpd.technicalsupport.config.reconciliation.ReconciliationProperties;
import it.gov.pagopa.gpd.technicalsupport.exception.AppException;
import it.gov.pagopa.gpd.technicalsupport.model.gpd.ServiceType;
import it.gov.pagopa.gpd.technicalsupport.model.reconciliation.ReconciliationRangeRequest;
import it.gov.pagopa.gpd.technicalsupport.model.reconciliation.ReconciliationRangeSnapshot;
import it.gov.pagopa.gpd.technicalsupport.model.reconciliation.cosmos.ReconciliationRangeDocument;
import it.gov.pagopa.gpd.technicalsupport.service.reconciliation.mapper.ReconciliationRangeDocumentFactory;
import it.gov.pagopa.gpd.technicalsupport.service.reconciliation.store.cosmos.CosmosReconciliationRangeStore;
import java.time.Clock;
import java.time.Instant;
import java.time.LocalDate;
import java.time.Month;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpStatus;

class ReconciliationRangeServiceTest {
  private static final String KEY = "range-api-test";
  private final CosmosReconciliationRangeStore store = mock(CosmosReconciliationRangeStore.class);
  private final ReconciliationRangeService service = new ReconciliationRangeService(store, "dev");
  private ReconciliationRangeRequest request;
  private ReconciliationRangeDocument document;

  @BeforeEach
  void setUp() {
    var clock = Clock.fixed(Instant.parse("2026-12-11T12:00:00Z"), ZoneOffset.UTC);
    var factory = new ReconciliationRangeDocumentFactory(new ReconciliationRangeIdentity(),
        new ReconciliationRangeValidator(new ReconciliationProperties(), clock), clock);
    request = new ReconciliationRangeRequest(LocalDate.of(2026, Month.OCTOBER, 1),
        LocalDate.of(2026, Month.OCTOBER, 3), List.of(ServiceType.WISP, ServiceType.GPD));
    document = factory.newCreated("dev", KEY, request);
  }

  @Test
  void createPersistsInServerEnvironmentAndReturnsProgressOnly() {
    when(store.createOrRead("dev", KEY, request)).thenReturn(snapshot(document));
    var response = service.create(KEY, request);
    assertThat(response.executionId()).isEqualTo(document.executionId());
    assertThat(response.environment()).isEqualTo("dev");
    assertThat(response.from()).isEqualTo("2026-10-01");
    assertThat(response.to()).isEqualTo("2026-10-03");
    assertThat(response.serviceTypes()).containsExactly("GPD", "WISP");
    assertThat(response.status()).isEqualTo("CREATED");
    assertThat(response.currentDay()).isEqualTo(document.currentDay());
    assertThat(response.totalDays()).isEqualTo(3);
    assertThat(response.completedDays()).isZero();
    assertThat(response.remainingDays()).isEqualTo(3);
    assertThat(response.createdAt()).isEqualTo(document.createdAt());
    assertThat(response.updatedAt()).isEqualTo(document.updatedAt());
    assertThat(response.completedAt()).isNull();
    assertThat(response.lastError()).isEmpty();
    verify(store).createOrRead("dev", KEY, request);
    verifyNoMoreInteractions(store);
  }

  @Test
  void replayReturnsExistingCompletedRangeWithoutResettingIt() {
    var completed = document.toBuilder().status("COMPLETED").completedDays(3).remainingDays(0)
        .currentDay(null).completedAt("2026-12-11T12:05:00Z").build();
    when(store.createOrRead("dev", KEY, request)).thenReturn(snapshot(completed));
    var response = service.create(KEY, request);
    assertThat(response.status()).isEqualTo("COMPLETED");
    assertThat(response.completedDays()).isEqualTo(3);
    assertThat(response.remainingDays()).isZero();
    assertThat(response.currentDay()).isNull();
    assertThat(response.completedAt()).isEqualTo(completed.completedAt());
    verify(store).createOrRead("dev", KEY, request);
    verifyNoMoreInteractions(store);
  }

  @Test
  void conflictingRequestIsPropagated() {
    var conflict = new AppException(HttpStatus.CONFLICT, "Conflict", "Different parameters");
    when(store.createOrRead("dev", KEY, request)).thenThrow(conflict);
    assertThatThrownBy(() -> service.create(KEY, request)).isSameAs(conflict);
  }

  @Test
  void getReturnsFailureDetailsAndProgress() {
    var failed = document.toBuilder().status("FAILED")
        .lastError(Map.of("code", "DAILY_FAILED", "message", "Daily run failed")).build();
    String id = document.executionId();
    when(store.get(id)).thenReturn(snapshot(failed));
    var response = service.get(id);
    assertThat(response.status()).isEqualTo("FAILED");
    assertThat(response.lastError()).containsEntry("code", "DAILY_FAILED");
    verify(store).get(id);
    verifyNoMoreInteractions(store);
  }

  @Test
  void getHidesRangesFromOtherEnvironments() {
    String id = document.executionId();
    when(store.get(id)).thenReturn(snapshot(document.toBuilder().environment("uat").build()));
    assertThatThrownBy(() -> service.get(id)).isInstanceOfSatisfying(AppException.class,
        error -> assertThat(error.getHttpStatus()).isEqualTo(HttpStatus.NOT_FOUND));
  }

  @Test
  void storeFailureDoesNotProduceAnAcceptedResponse() {
    var unavailable = new IllegalStateException("Cosmos unavailable");
    when(store.createOrRead("dev", KEY, request)).thenThrow(unavailable);
    assertThatThrownBy(() -> service.create(KEY, request)).isSameAs(unavailable);
  }

  private ReconciliationRangeSnapshot snapshot(ReconciliationRangeDocument value) {
    return new ReconciliationRangeSnapshot(value, "etag");
  }
}
