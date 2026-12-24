package com.flashsale.payment;

import java.time.Instant;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;

import jakarta.annotation.PreDestroy;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.core.env.Environment;
import org.springframework.http.MediaType;
import org.springframework.stereotype.Component;
import org.springframework.web.client.RestClient;

/** Plays a payment provider: it waits, then calls our own webhook over HTTP with a signature, as a real one would. */
@Component
class FakeGateway implements PaymentGateway {

	private static final Logger log = LoggerFactory.getLogger(FakeGateway.class);

	private final ScheduledExecutorService threads = Executors.newScheduledThreadPool(4);
	private final RestClient http = RestClient.create();
	private final CallbackSignature signature;
	private final Environment environment;

	FakeGateway(CallbackSignature signature, Environment environment) {
		this.signature = signature;
		this.environment = environment;
	}

	@Override
	public void charge(String gatewayRef, long amountPaise, Outcome outcome) {
		String result = outcome == Outcome.FAIL ? "FAILED" : "SUCCEEDED";
		long delayMs = outcome == Outcome.SLOW_SUCCESS ? 10_000 : 1_000;
		threads.schedule(() -> callBack(gatewayRef, result), delayMs, TimeUnit.MILLISECONDS);
		if (outcome == Outcome.DUPLICATE) {
			threads.schedule(() -> callBack(gatewayRef, result), delayMs + 500, TimeUnit.MILLISECONDS);
		}
	}

	@Override
	public void refund(String gatewayRef, long amountPaise) {
		log.info("Fake gateway refunded payment {}", gatewayRef);
	}

	// shortcut: a callback lost to a restart is never sent again, a real provider would retry
	private void callBack(String gatewayRef, String status) {
		try {
			String body = "{\"gatewayRef\":\"" + gatewayRef + "\",\"status\":\"" + status + "\"}";
			String timestamp = String.valueOf(Instant.now().getEpochSecond());
			http.post()
					.uri("http://localhost:" + environment.getProperty("local.server.port") + "/api/webhooks/payments")
					.contentType(MediaType.APPLICATION_JSON)
					.header("X-Timestamp", timestamp)
					.header("X-Signature", signature.sign(timestamp, body))
					.body(body)
					.retrieve()
					.toBodilessEntity();
		}
		catch (RuntimeException e) {
			log.error("The callback for payment {} failed", gatewayRef, e);
		}
	}

	@PreDestroy
	void stop() {
		threads.shutdownNow();
	}
}
