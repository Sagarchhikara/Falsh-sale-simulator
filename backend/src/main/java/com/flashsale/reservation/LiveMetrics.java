package com.flashsale.reservation;

import java.util.List;
import java.util.Queue;
import java.util.concurrent.ConcurrentLinkedQueue;
import java.util.concurrent.atomic.LongAdder;
import java.util.function.Supplier;

import org.springframework.stereotype.Component;

import com.flashsale.common.ApiException;
import com.flashsale.common.ErrorCode;
import com.flashsale.reservation.ReservationService.Result;

/** Counts reserve requests for the dashboard. These numbers are only for watching; k6 measures the real results. */
@Component
public class LiveMetrics {

	/** Everything counted since the previous call to next(). */
	public record Counts(long requests, long reserved, long soldOut, long errors, double p95Ms) {
	}

	private static class Bucket {
		final LongAdder reserved = new LongAdder();
		final LongAdder soldOut = new LongAdder();
		final LongAdder errors = new LongAdder();
		final Queue<Long> nanos = new ConcurrentLinkedQueue<>();
	}

	private volatile Bucket current = new Bucket();

	Reservation measure(Supplier<Reservation> request) {
		long start = System.nanoTime();
		// shortcut: a request that ends exactly as next() swaps buckets can be missed, fine for a live view
		Bucket bucket = null;
		try {
			Reservation result = request.get();
			bucket = current;
			if (result.isNew()) {
				bucket.reserved.increment();
			}
			return result;
		}
		catch (ApiException e) {
			bucket = current;
			if (e.code() == ErrorCode.SOLD_OUT) {
				bucket.soldOut.increment();
			}
			throw e;
		}
		catch (RuntimeException e) {
			bucket = current;
			bucket.errors.increment();
			throw e;
		}
		finally {
			if (bucket != null) {
				bucket.nanos.add(System.nanoTime() - start);
			}
		}
	}

	/** For requests that were answered together, so each of them took the whole time. */
	void add(List<Result> results, long nanos) {
		Bucket bucket = current;
		for (Result result : results) {
			if (result.reservation() != null && result.reservation().isNew()) {
				bucket.reserved.increment();
			}
			if (result.refusal() != null && result.refusal().code() == ErrorCode.SOLD_OUT) {
				bucket.soldOut.increment();
			}
			bucket.nanos.add(nanos);
		}
	}

	/** Returns the counts so far and starts again from zero. */
	public Counts next() {
		Bucket done = current;
		current = new Bucket();
		long[] sorted = done.nanos.stream().mapToLong(Long::longValue).sorted().toArray();
		double p95 = sorted.length == 0 ? 0 : sorted[(int) Math.ceil(sorted.length * 0.95) - 1] / 1_000_000.0;
		return new Counts(sorted.length, done.reserved.sum(), done.soldOut.sum(), done.errors.sum(), p95);
	}
}
