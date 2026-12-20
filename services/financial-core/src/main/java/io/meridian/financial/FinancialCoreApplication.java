package io.meridian.financial;

import org.springframework.boot.SpringApplication;
import org.springframework.boot.autoconfigure.SpringBootApplication;
import org.springframework.scheduling.annotation.EnableScheduling;

@SpringBootApplication
@EnableScheduling
public class FinancialCoreApplication {
    public static void main(String[] args) {
        SpringApplication.run(FinancialCoreApplication.class, args);
    }
}
