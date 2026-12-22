package io.meridian.settlement;

import org.springframework.boot.SpringApplication;
import org.springframework.boot.autoconfigure.SpringBootApplication;
import org.springframework.scheduling.annotation.EnableScheduling;

@SpringBootApplication
@EnableScheduling
public class SettlementOperationsApplication {
    public static void main(String[] args) {
        SpringApplication.run(SettlementOperationsApplication.class, args);
    }
}
