package io.meridian.merchant;

import org.springframework.boot.SpringApplication;
import org.springframework.boot.autoconfigure.SpringBootApplication;
import org.springframework.scheduling.annotation.EnableScheduling;

@SpringBootApplication
@EnableScheduling
public class MerchantManagementApplication {
    public static void main(String[] args) {
        SpringApplication.run(MerchantManagementApplication.class, args);
    }
}
