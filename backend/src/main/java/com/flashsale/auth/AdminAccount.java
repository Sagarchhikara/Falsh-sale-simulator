package com.flashsale.auth;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.ApplicationArguments;
import org.springframework.boot.ApplicationRunner;
import org.springframework.stereotype.Component;

/** Creates the admin from ADMIN_EMAIL and ADMIN_PASSWORD at startup, if it doesn't exist yet. */
@Component
class AdminAccount implements ApplicationRunner {

	private static final Logger log = LoggerFactory.getLogger(AdminAccount.class);

	private final UserService users;
	private final String email;
	private final String password;

	AdminAccount(UserService users, @Value("${ADMIN_EMAIL:}") String email,
			@Value("${ADMIN_PASSWORD:}") String password) {
		this.users = users;
		this.email = AuthController.cleanEmail(email);
		this.password = password;
	}

	@Override
	public void run(ApplicationArguments args) {
		if (email.isEmpty() || password.isEmpty()) {
			log.warn("No admin account created: ADMIN_EMAIL or ADMIN_PASSWORD is not set");
			return;
		}
		if (password.length() < 8) {
			throw new IllegalStateException("ADMIN_PASSWORD must have at least 8 characters");
		}
		users.insert(email, password, Role.ADMIN);
		if (users.byEmail(email).orElseThrow().role() != Role.ADMIN) {
			throw new IllegalStateException("ADMIN_EMAIL already belongs to a buyer. Use another email.");
		}
	}
}
