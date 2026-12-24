package com.flashsale.race;

import java.util.Optional;
import java.util.UUID;

import jakarta.servlet.http.HttpServletRequest;

import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;

import com.flashsale.common.ApiException;
import com.flashsale.common.ErrorCode;

@RestController
@RequestMapping("/api/races")
class RaceController {

	private final RaceService races;

	RaceController(RaceService races) {
		this.races = races;
	}

	@PostMapping
	@ResponseStatus(HttpStatus.CREATED)
	Race run(HttpServletRequest request) {
		return races.run(request.getRemoteAddr());
	}

	@GetMapping(path = "/latest", produces = MediaType.APPLICATION_JSON_VALUE)
	String latest() {
		return found(races.latest());
	}

	@GetMapping(path = "/{id}", produces = MediaType.APPLICATION_JSON_VALUE)
	String one(@PathVariable UUID id) {
		return found(races.byId(id));
	}

	private static String found(Optional<String> race) {
		return race.orElseThrow(() -> new ApiException(ErrorCode.NOT_FOUND, "This race doesn't exist."));
	}
}
