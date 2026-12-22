package it.gov.pagopa.gpd.technicalsupport.worker;

import it.gov.pagopa.gpd.technicalsupport.service.reconciliation.ReconciliationRangeLease;
import java.net.URI;
import java.time.Duration;
import java.util.Set;
import lombok.Getter;
import lombok.Setter;
import org.springframework.boot.context.properties.ConfigurationProperties;

@Getter
@Setter
@ConfigurationProperties(prefix = ReconciliationRangeWorkerProperties.PREFIX)
public class ReconciliationRangeWorkerProperties {
  public static final String PREFIX = "reconciliation.range.worker";
  public static final String PROFILE = "reconciliation-range-worker";
  private static final Set<String> ENVIRONMENTS = Set.of("dev", "uat", "prod");
  private String environment;
  private URI apiBaseUrl;
  private String apiKey;
  private Duration pollInterval = Duration.ofSeconds(30);
  private Duration dailyTimeout = Duration.ofDays(1);
  private Duration connectTimeout = Duration.ofSeconds(3);
  private Duration requestTimeout = Duration.ofSeconds(15);
  private Duration shutdownGrace = Duration.ofSeconds(30);
  private Duration scanInterval = Duration.ofSeconds(5);
  private int discoveryPageSize = 10;

  public void validate() {
    if (environment == null || !ENVIRONMENTS.contains(environment) || apiBaseUrl == null) {
      throw new IllegalArgumentException("Worker requires environment (dev/uat/prod) and API base URL");
    }

    validateDiscovery();
    validatePolling();
    requirePositive(dailyTimeout);
    requirePositive(connectTimeout);
    requirePositive(requestTimeout);
    requirePositive(shutdownGrace);
    if (requestTimeout.compareTo(Duration.ofSeconds(ReconciliationRangeLease.DEFAULT_LEASE_SECONDS)) >= 0) {
      throw new IllegalArgumentException("HTTP request timeout must be shorter than the range lease");
    }
  }

  private void validatePolling() {
    if (pollInterval == null || pollInterval.compareTo(Duration.ofSeconds(1)) < 0
        || pollInterval.compareTo(Duration.ofSeconds(30)) > 0) {
      throw new IllegalArgumentException("Worker polling interval must be between 1 and 30 seconds");
    }
  }

  private void requirePositive(Duration value) {
    if (value == null || value.isZero() || value.isNegative()) {
      throw new IllegalArgumentException("Worker timeouts must be positive");
    }
    try {
      if (value.toNanos() <= 0) {
        throw new IllegalArgumentException("Worker timeout must be representable in nanoseconds");
      }
    } catch (ArithmeticException error) {
      throw new IllegalArgumentException("Worker timeout is too large", error);
    }
  }

  private void validateDiscovery() {
    if (scanInterval == null
        || scanInterval.compareTo(Duration.ofSeconds(1)) < 0
        || scanInterval.compareTo(Duration.ofSeconds(30)) > 0) {
      throw new IllegalArgumentException(
          "Scan interval must be between 1 and 30 seconds");
    }

    if (discoveryPageSize < 1 || discoveryPageSize > 100) {
      throw new IllegalArgumentException(
          "Discovery page size must be between 1 and 100");
    }
  }
}
