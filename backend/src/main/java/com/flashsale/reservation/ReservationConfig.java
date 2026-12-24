package com.flashsale.reservation;

import java.util.Set;

import javax.sql.DataSource;

import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.core.env.Environment;
import org.springframework.core.env.Profiles;

@Configuration
class ReservationConfig {

	/** Load-test sales can be bought only while the test tools are on. Race sales never can, through this service. */
	@Bean
	ReservationService reservationService(DataSource pool, Environment environment) {
		boolean loadtest = environment.acceptsProfiles(Profiles.of("loadtest"));
		return new ReservationService(pool, loadtest ? Set.of("SHOP", "LOADTEST") : Set.of("SHOP"));
	}
}
