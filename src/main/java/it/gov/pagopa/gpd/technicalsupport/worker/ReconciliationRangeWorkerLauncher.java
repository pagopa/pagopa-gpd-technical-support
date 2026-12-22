package it.gov.pagopa.gpd.technicalsupport.worker;

import it.gov.pagopa.gpd.technicalsupport.service.reconciliation.ReconciliationRangeStopSignal;
import java.util.Arrays;
import lombok.extern.slf4j.Slf4j;
import org.springframework.boot.SpringApplication;
import org.springframework.boot.WebApplicationType;
import org.springframework.context.ConfigurableApplicationContext;

@Slf4j
public final class ReconciliationRangeWorkerLauncher {
  private static final int ERROR = 1;
  public static final String MODE_ARGUMENT = "--reconciliation-range-worker";

  private ReconciliationRangeWorkerLauncher() {}

  public static boolean isWorkerMode(String[] args) {
    return args != null && Arrays.asList(args).contains(MODE_ARGUMENT);
  }

  public static int run(String[] args) {
    var application = new SpringApplication(ReconciliationRangeWorkerBootstrapConfiguration.class);
    application.setWebApplicationType(WebApplicationType.NONE);
    application.setAdditionalProfiles(ReconciliationRangeWorkerProperties.PROFILE);
    application.setRegisterShutdownHook(false);
    ReconciliationRangeWorkerShutdown shutdown = null;
    Thread hook = null;
    try (ConfigurableApplicationContext context = application.run(args)) {
      var properties = context.getBean(ReconciliationRangeWorkerProperties.class);
      var signal = new ReconciliationRangeStopSignal();
      shutdown = new ReconciliationRangeWorkerShutdown(signal, properties.getShutdownGrace());
      hook = new Thread(shutdown::requestStopAndAwait, "range-worker-shutdown");
      Runtime.getRuntime().addShutdownHook(hook);
      return executeWorker(context, signal);
    } catch (RuntimeException error) {
      log.error("Range worker failed during startup, execution or shutdown", error);
      return ERROR;
    } finally {
      if (shutdown != null) {
        shutdown.finished();
      }
      removeHook(hook);
    }
  }

  static int executeWorker(
      ConfigurableApplicationContext context,
      ReconciliationRangeStopSignal signal) {
    context.getBean(ReconciliationRangeDispatcher.class).run(signal);
    return 0;
  }

  private static void removeHook(Thread hook) {
    if (hook == null) {
      return;
    }
    try {
      Runtime.getRuntime().removeShutdownHook(hook);
    } catch (IllegalStateException error) {
      log.debug("JVM shutdown already in progress; worker context has finished closing", error);
    }
  }
}
