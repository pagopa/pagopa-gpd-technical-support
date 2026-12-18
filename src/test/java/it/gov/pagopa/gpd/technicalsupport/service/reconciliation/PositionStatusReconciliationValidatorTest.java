package it.gov.pagopa.gpd.technicalsupport.service.reconciliation;

import static org.assertj.core.api.Assertions.assertThatCode;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import it.gov.pagopa.gpd.technicalsupport.config.reconciliation.ReconciliationProperties;
import it.gov.pagopa.gpd.technicalsupport.exception.AppException;
import it.gov.pagopa.gpd.technicalsupport.model.gpd.ServiceType;
import it.gov.pagopa.gpd.technicalsupport.model.reconciliation.PositionStatusReconciliationRequest;
import java.time.Clock;
import java.time.Month;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneOffset;
import java.util.List;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

class PositionStatusReconciliationValidatorTest {

  private PositionStatusReconciliationValidator validator;

  @BeforeEach
  void setUp() {
    ReconciliationProperties properties = new ReconciliationProperties();
    properties.setMaxProcessingWindowDays(7);
    properties.setMinProcessingDelayDays(1);

    Clock clock = Clock.fixed(Instant.parse("2026-05-29T10:00:00Z"), ZoneOffset.UTC);

    validator = new PositionStatusReconciliationValidator(properties, clock);
  }

  @Test
  void validate_shouldRejectWhenToIsBeforeFrom() {
    PositionStatusReconciliationRequest request =
        new PositionStatusReconciliationRequest(
            LocalDate.of(2026, Month.MAY, 20),
            LocalDate.of(2026, Month.MAY, 19),
            List.of(ServiceType.GPD),
            false);

    assertThatThrownBy(() -> validator.validate(request))
        .isInstanceOf(AppException.class)
        .hasMessageContaining("'to' must be greater than or equal to 'from'");
  }

  @Test
  void validate_shouldRejectWhenIntervalExceedsConfiguredLimit() {
    PositionStatusReconciliationRequest request =
        new PositionStatusReconciliationRequest(
            LocalDate.of(2026, Month.MAY, 1),
            LocalDate.of(2026, Month.MAY, 20),
            List.of(ServiceType.GPD),
            false);

    assertThatThrownBy(() -> validator.validate(request))
        .isInstanceOf(AppException.class)
        .hasMessageContaining("exceeds the configured maximum");
  }

  @Test
  void validate_shouldRejectTooRecentInterval() {
    PositionStatusReconciliationRequest request =
        new PositionStatusReconciliationRequest(
            LocalDate.of(2026, Month.MAY, 29),
            LocalDate.of(2026, Month.MAY, 29),
            List.of(ServiceType.GPD),
            false);

    assertThatThrownBy(() -> validator.validate(request))
        .isInstanceOf(AppException.class)
        .hasMessageContaining("too recent");
  }

  @Test
  void validate_shouldAcceptThreeInclusiveDaysByDefault() {
    PositionStatusReconciliationValidator defaultValidator = new PositionStatusReconciliationValidator(
        new ReconciliationProperties(),
        Clock.fixed(Instant.parse("2026-05-29T10:00:00Z"), ZoneOffset.UTC));
    PositionStatusReconciliationRequest request = new PositionStatusReconciliationRequest(
        LocalDate.of(2026, Month.MAY, 20), LocalDate.of(2026, Month.MAY, 22),
        List.of(ServiceType.GPD), false);

    assertThatCode(() -> defaultValidator.validate(request)).doesNotThrowAnyException();
  }

  @Test
  void validate_shouldRejectFourInclusiveDaysByDefault() {
    PositionStatusReconciliationValidator defaultValidator = new PositionStatusReconciliationValidator(
        new ReconciliationProperties(),
        Clock.fixed(Instant.parse("2026-05-29T10:00:00Z"), ZoneOffset.UTC));
    PositionStatusReconciliationRequest request = new PositionStatusReconciliationRequest(
        LocalDate.of(2026, Month.MAY, 20), LocalDate.of(2026, Month.MAY, 23),
        List.of(ServiceType.GPD), false);

    assertThatThrownBy(() -> defaultValidator.validate(request))
        .isInstanceOf(AppException.class)
        .hasMessageContaining("maximum of 3 days");
  }

  @Test
  void validate_shouldHonorConfiguredWindowOverride() {
    PositionStatusReconciliationRequest request = new PositionStatusReconciliationRequest(
        LocalDate.of(2026, Month.MAY, 20), LocalDate.of(2026, Month.MAY, 26),
        List.of(ServiceType.GPD), false);

    assertThatCode(() -> validator.validate(request)).doesNotThrowAnyException();
  }
}