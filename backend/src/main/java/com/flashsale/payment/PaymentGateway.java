package com.flashsale.payment;

/** What we need from a payment provider. A real one could replace the fake without changing PaymentService. */
interface PaymentGateway {

	enum Outcome {
		SUCCESS, FAIL, SLOW_SUCCESS, DUPLICATE
	}

	/** Returns at once. The result comes later as a signed callback. */
	void charge(String gatewayRef, long amountPaise, Outcome outcome);

	/** Must be safe to call twice for the same payment. */
	void refund(String gatewayRef, long amountPaise);
}
