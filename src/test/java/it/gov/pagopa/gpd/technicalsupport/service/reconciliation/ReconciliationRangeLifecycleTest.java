package it.gov.pagopa.gpd.technicalsupport.service.reconciliation;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.verifyNoMoreInteractions;
import static org.mockito.Mockito.when;

import com.azure.cosmos.CosmosException;
import it.gov.pagopa.gpd.technicalsupport.exception.ReconciliationRangeLeaseLostException;
import it.gov.pagopa.gpd.technicalsupport.model.reconciliation.ReconciliationRangeAction;
import it.gov.pagopa.gpd.technicalsupport.model.reconciliation.ReconciliationRangeSnapshot;
import it.gov.pagopa.gpd.technicalsupport.model.reconciliation.cosmos.ReconciliationRangeDocument;
import it.gov.pagopa.gpd.technicalsupport.service.reconciliation.store.cosmos.CosmosReconciliationRangeStore;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;

class ReconciliationRangeLifecycleTest {
  private static final Instant NOW = Instant.parse("2026-11-27T09:00:00Z");
  private static final UUID OWNER = UUID.fromString("c3875b73-5aeb-4b6d-a3c1-a5ad38033bb9");
  private static final UUID OTHER = UUID.fromString("f211d754-912c-41e1-9797-99a039a955de");
  private CosmosReconciliationRangeStore store;
  private ReconciliationRangeSnapshot current;
  private ReconciliationRangeLifecycle lifecycle;

  @BeforeEach
  void setUp() {
    store = mock(CosmosReconciliationRangeStore.class);
    Clock clock = Clock.fixed(NOW, ZoneOffset.UTC);
    var document = ReconciliationRangeDocument.builder().id("summary").documentType("RANGE")
        .schemaVersion(1).executionId("2ec4a982-9faa-4a24-a794-fc28c385ea56")
        .status("RUNNING").ownerId(OWNER.toString()).leaseExpiresAt(NOW.plusSeconds(120).toString())
        .completedDays(5).remainingDays(25).currentDay("2026-09-06")
        .currentDispatch(Map.of("intentId", "original-intent")).build();
    current = new ReconciliationRangeSnapshot(document, "before-etag");
    when(store.replace(any(ReconciliationRangeSnapshot.class), any(ReconciliationRangeDocument.class)))
        .thenAnswer(call -> new ReconciliationRangeSnapshot(call.getArgument(1), "after-etag"));
    lifecycle = new ReconciliationRangeLifecycle(new ReconciliationRangeLease(store, clock), store, clock);
  }

  @ParameterizedTest
  @EnumSource(value = ReconciliationRangeAction.class, names = {"FAILED", "BLOCKED"})
  void haltPersistsErrorAndReleasesOwnerWithoutChangingProgress(ReconciliationRangeAction action) {
    var stopped = lifecycle.halt(current, OWNER, action, "TEST_ERROR", "Inspect the daily run");
    var document = stopped.document();
    assertThat(document.status()).isEqualTo(action.name());
    assertThat(document.ownerId()).isNull();
    assertThat(document.leaseExpiresAt()).isNull();
    assertThat(document.completedDays()).isEqualTo(5);
    assertThat(document.remainingDays()).isEqualTo(25);
    assertThat(document.currentDay()).isEqualTo("2026-09-06");
    assertThat(document.currentDispatch()).isEqualTo(current.document().currentDispatch());
    assertThat(document.lastError()).containsEntry("code", "TEST_ERROR")
        .containsEntry("message", "Inspect the daily run")
        .containsEntry("day", "2026-09-06").containsEntry("at", NOW.toString());
    assertThat(current.document().lastError()).isNull();
    assertThat(stopped.etag()).isEqualTo("after-etag");
  }

  @Test
  void renewRefreshesHeartbeatUsingTheDefaultLeaseDuration() {
    var renewed = lifecycle.renew(current, OWNER);
    assertThat(renewed.document().heartbeatAt()).isEqualTo(NOW.toString());
    assertThat(renewed.document().leaseExpiresAt()).isEqualTo(NOW.plusSeconds(120).toString());
  }

  @ParameterizedTest
  @EnumSource(value = ReconciliationRangeAction.class, names = {"WAIT", "ADVANCED", "COMPLETED", "PAUSED"})
  void unsupportedStopActionIsRejectedBeforeWriting(ReconciliationRangeAction action) {
    assertThatThrownBy(() -> lifecycle.halt(current, OWNER, action, "ERROR", "message"))
        .isInstanceOf(IllegalArgumentException.class);
    verifyNoInteractions(store);
  }

  @Test
  void missingErrorDetailsAreRejectedBeforeWriting() {
    var invalid = List.of(new String[] {null, "message"}, new String[] {" ", "message"},
        new String[] {"ERROR", null}, new String[] {"ERROR", " "});
    for (String[] pair : invalid) {
      assertThatThrownBy(() -> lifecycle.halt(current, OWNER, ReconciliationRangeAction.BLOCKED, pair[0], pair[1]))
          .isInstanceOf(IllegalArgumentException.class);
    }
    verifyNoInteractions(store);
  }

  @Test
  void wrongOwnerCannotStopTheRange() {
    assertThatThrownBy(() -> lifecycle.halt(current, OTHER, ReconciliationRangeAction.BLOCKED, "ERROR", "message"))
        .isInstanceOf(ReconciliationRangeLeaseLostException.class);
    verifyNoInteractions(store);
  }

  @Test
  void expiredOwnerCannotStopTheRange() {
    var document = current.document().toBuilder().leaseExpiresAt(NOW.toString()).build();
    var expired = new ReconciliationRangeSnapshot(document, current.etag());
    assertThatThrownBy(() -> lifecycle.halt(expired, OWNER, ReconciliationRangeAction.BLOCKED, "ERROR", "message"))
        .isInstanceOf(ReconciliationRangeLeaseLostException.class);
    verifyNoInteractions(store);
  }

  @Test
  void staleEtagDoesNotPermitStoppingAnotherOwnersExecution() {
    var conflict = mock(CosmosException.class);
    when(conflict.getStatusCode()).thenReturn(412);
    doThrow(conflict).when(store).replace(
        any(ReconciliationRangeSnapshot.class), any(ReconciliationRangeDocument.class));
    assertThatThrownBy(() -> lifecycle.halt(current, OWNER, ReconciliationRangeAction.BLOCKED, "ERROR", "message"))
        .isInstanceOf(ReconciliationRangeLeaseLostException.class).hasCause(conflict);
    verify(store).replace(any(ReconciliationRangeSnapshot.class), any(ReconciliationRangeDocument.class));
    verifyNoMoreInteractions(store);
  }

  @Test
  void cosmosOutageIsPropagatedWithoutReportingSuccessfulStop() {
    var failure = mock(CosmosException.class);
    when(failure.getStatusCode()).thenReturn(503);
    doThrow(failure).when(store).replace(
        any(ReconciliationRangeSnapshot.class), any(ReconciliationRangeDocument.class));
    assertThatThrownBy(() -> lifecycle.halt(current, OWNER, ReconciliationRangeAction.BLOCKED, "ERROR", "message"))
        .isSameAs(failure);
    assertThat(current.document().status()).isEqualTo("RUNNING");
  }
}
