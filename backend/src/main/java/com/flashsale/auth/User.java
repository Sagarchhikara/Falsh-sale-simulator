package com.flashsale.auth;

import java.util.UUID;

/** One row of the users table. Never send this to a client: it holds the password hash. */
record User(UUID id, String email, String passwordHash, Role role) {
}
