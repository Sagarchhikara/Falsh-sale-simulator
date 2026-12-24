package com.flashsale.auth;

import java.util.Locale;
import java.util.UUID;

import jakarta.validation.Valid;
import jakarta.validation.constraints.Email;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Size;

import org.springframework.http.HttpStatus;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping("/api")
class AuthController {

	record RegisterRequest(@NotBlank @Email @Size(max = 254) String email,
			@NotNull @Size(min = 8, message = "must have at least 8 characters") String password) {
		RegisterRequest {
			email = cleanEmail(email);
		}
	}

	record LoginRequest(@NotBlank @Email String email, @NotNull String password) {
		LoginRequest {
			email = cleanEmail(email);
		}
	}

	record TokenResponse(String token) {
	}

	record UserResponse(UUID id, String email, Role role) {
	}

	private final UserService users;

	AuthController(UserService users) {
		this.users = users;
	}

	@PostMapping("/auth/register")
	@ResponseStatus(HttpStatus.CREATED)
	UserResponse register(@Valid @RequestBody RegisterRequest request) {
		return response(users.register(request.email(), request.password()));
	}

	@PostMapping("/auth/login")
	TokenResponse login(@Valid @RequestBody LoginRequest request) {
		return new TokenResponse(users.login(request.email(), request.password()));
	}

	@GetMapping("/me")
	UserResponse me(@AuthenticationPrincipal Jwt token) {
		return response(users.byId(UUID.fromString(token.getSubject())));
	}

	/** Runs before validation, so spaces around an email don't make it invalid. */
	static String cleanEmail(String email) {
		return email == null ? null : email.strip().toLowerCase(Locale.ROOT);
	}

	private static UserResponse response(User user) {
		return new UserResponse(user.id(), user.email(), user.role());
	}
}
