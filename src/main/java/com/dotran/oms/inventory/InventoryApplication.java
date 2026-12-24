package com.dotran.oms.inventory;

import org.springframework.boot.SpringApplication;
import org.springframework.boot.autoconfigure.SpringBootApplication;
import org.springframework.boot.autoconfigure.security.servlet.UserDetailsServiceAutoConfiguration;
import org.springframework.scheduling.annotation.EnableScheduling;

// UserDetailsServiceAutoConfiguration excluded: the token chains (SecurityConfig) do not make it back off, and it would
// create a generated in-memory user and log its password.
@SpringBootApplication(scanBasePackages = "com.dotran.oms", exclude = UserDetailsServiceAutoConfiguration.class)
@EnableScheduling
public class InventoryApplication {

	public static void main(String[] args) {
		SpringApplication.run(InventoryApplication.class, args);
	}

}
