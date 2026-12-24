package com.flashsale;

import java.lang.annotation.Retention;
import java.lang.annotation.RetentionPolicy;

import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

/** Runs a test once for each strategy that must never oversell. */
@Retention(RetentionPolicy.RUNTIME)
@ParameterizedTest
@ValueSource(strings = { "ROW_LOCK", "ATOMIC", "REDIS", "QUEUE" })
public @interface EveryFixedStrategy {
}
