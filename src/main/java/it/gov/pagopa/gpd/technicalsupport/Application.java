package it.gov.pagopa.gpd.technicalsupport;

import it.gov.pagopa.gpd.technicalsupport.worker.ReconciliationRangeWorkerLauncher;
import org.springframework.boot.SpringApplication;
import org.springframework.boot.autoconfigure.SpringBootApplication;
import org.springframework.boot.jdbc.autoconfigure.DataSourceAutoConfiguration;
import org.springframework.cloud.openfeign.EnableFeignClients;
import org.springframework.scheduling.annotation.EnableAsync;

@EnableAsync
@EnableFeignClients
@SpringBootApplication(exclude = DataSourceAutoConfiguration.class)
public class Application {

  public static void main(String[] args) {
    if (ReconciliationRangeWorkerLauncher.isWorkerMode(args)) {
      System.exit(ReconciliationRangeWorkerLauncher.run(args));
      return;
    }
    SpringApplication.run(Application.class, args);
  }
}
