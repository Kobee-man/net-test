package edu.mailpractice;

import org.springframework.boot.SpringApplication;
import org.springframework.boot.autoconfigure.SpringBootApplication;

@SpringBootApplication
@org.springframework.scheduling.annotation.EnableScheduling
public class MailSystemApplication {
    public static void main(String[] args) {
        SpringApplication.run(MailSystemApplication.class, args);
    }
}
