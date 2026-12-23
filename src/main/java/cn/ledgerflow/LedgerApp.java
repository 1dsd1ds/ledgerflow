package cn.ledgerflow;

import org.springframework.boot.SpringApplication;
import org.springframework.boot.autoconfigure.SpringBootApplication;
import org.springframework.scheduling.annotation.EnableScheduling;

@SpringBootApplication
@EnableScheduling
public class LedgerApp {
    public static void main(String[] args) {
        SpringApplication.run(LedgerApp.class,args);
    }
}
