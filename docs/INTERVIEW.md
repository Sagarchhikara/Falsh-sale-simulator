# Interview notes

For Sagar, not for visitors. Read a part, close it, and say the answer aloud in your own words. Then open the file it names and find the line that proves it.

## The project in 30 seconds

> Many people press Buy at the same moment. A simple checkout reads the stock, checks it and writes it back, and two buyers can do that with the same number, so one unit is sold twice. This service sells the same stock in five ways, one broken and four correct, and measures them with 10,000 buyers for 100 units. The database makes the decision, so it stays correct with several servers too.

## The ten questions from the spec

**1. Why does the naive version oversell, step by step?**
Buyers A and B both read a stock of 7. Both pass the check in Java. A writes 6, and then B also writes 6, because B still works with the 7 it read. Two orders exist, but the stock went down by only one. This is called a lost update. ([NaiveStrategy](../backend/src/main/java/com/flashsale/reservation/NaiveStrategy.java))

**2. Why does one UPDATE with a condition fix it?**
Checking and taking happen in one statement, so nobody can get in between. PostgreSQL lets one transaction at a time change the row. The next buyer waits, and then PostgreSQL checks `available_stock > 0` again on the new value. At 0 no row matches, and the buyer hears "sold out". ([AtomicStrategy](../backend/src/main/java/com/flashsale/reservation/AtomicStrategy.java))

**3. What does `FOR UPDATE` lock, and when is the lock released?**
Only the rows it returns, here one sale. Other transactions can still read that row, but they can't change or lock it. The lock ends when the transaction commits or rolls back, so the transaction must be short. That is why no network call ever happens inside one.

**4. How could the row lock version deadlock, and what prevents it?**
Inserting an order takes a shared lock on its sale, because of the foreign key. If two buyers insert first, both hold that shared lock, and then each waits for the other before it can get `FOR UPDATE`. [RowLockStrategy](../backend/src/main/java/com/flashsale/reservation/RowLockStrategy.java) locks the sale before any insert. Expiry and cancellation also lock the sale first and the orders second.

**5. What happens when the same request arrives twice at the same moment?**
Both try to insert the same request ID, and the primary key allows one. The second insert waits for the first transaction. If that one commits, the second request finds its order and returns the same answer. If it rolls back, the second request goes on by itself.

**6. What happens when payment and expiry happen at the same moment?**
Each one updates the order only if its status is still RESERVED, and PostgreSQL lets one of them change the row first. The other one then matches no row. If expiry won, the payment is marked REFUND_DUE.

**7. Why refund a late payment and not reopen the order?**
The unit went back on sale and someone else may already own it. Reopening could oversell. A refund always works.

**8. What does `SKIP LOCKED` do if two servers run the expiry job?**
A query with `SKIP LOCKED` passes over rows that someone else has locked and doesn't wait for them. Here two servers that work on the same sale take turns, because each locks the sale first. `SKIP LOCKED` then passes over an order that a payment is changing at that moment. No unit is returned twice, because an order can leave RESERVED only once. ([OrderService](../backend/src/main/java/com/flashsale/order/OrderService.java), `expireBatch`)

**9. Where is the bottleneck, and which measurement shows it?**
Requests wait for a database connection. In a thread dump taken during a rush, 190 of the 200 request threads were waiting for one. More connections don't help, though: 20 were no faster than 10, and 50 were about a quarter slower. All buyers of a sale need the same row, so the extra connections wait for each other. The share of their busy time spent waiting for locks grew from about an eighth to about half. REDIS helps because most refusals never need a connection. (PostgreSQL's `pg_stat_activity` shows what each connection is waiting for.)

**10. What would change with 100 products, or with 10 servers?**
With 100 products, buyers of different products lock different rows, so they no longer wait for each other. With 10 servers nothing changes about correctness, because PostgreSQL decides. Three things need work: 10 servers with 10 connections each reach PostgreSQL's default limit of 100, the race limit per visitor is counted in each server's memory, and so are the live numbers on the dashboard.

## Three questions for each phase

### Phase 0: setup

- **Why must an applied migration never be edited?** Flyway stores a checksum of each file. If an old file changes, the app refuses to start, because databases that already ran it would differ from new ones. You add a new file instead.
- **Why does the backend wait for the database's health check?** The container starts before PostgreSQL accepts connections. Without waiting, the first start could fail.
- **Why does Compose refuse to start without `JWT_SECRET`?** A default secret in the code would let anyone create valid login tokens.

### Phase 1: accounts and sales

- **Why can't a buyer change their role inside the token?** The token is signed with a secret that only the server knows. Any change breaks the signature.
- **Why is BCrypt slow on purpose?** If the password table is stolen, each guess costs the attacker the same slow calculation.
- **How do two admins pressing Publish and End at once stay correct?** Each action is one UPDATE that names the allowed current status in its WHERE clause.

### Phase 2: break it

- **NAIVE runs in a transaction. Why does it still oversell?** At the default level, READ COMMITTED, a plain SELECT locks nothing. The transaction makes the changes all-or-nothing, but it doesn't stop two of them reading the same number.
- **Why are the 10,000 login tokens made before the run?** Logging in runs BCrypt. The test would then measure password hashing.
- **Why does k6 treat status 409 as expected?** "Sold out" is a correct answer for 9,900 of the 10,000 buyers.

### Phase 3: fix it

- **The request ID is inserted before the order it points to. Why does the foreign key allow that?** It is `DEFERRABLE INITIALLY DEFERRED`, so PostgreSQL checks it at commit.
- **What stops one buyer from getting two units with two different request IDs?** The unique index `one_active_order` on sale and buyer, which counts only held and paid orders.
- **ROW_LOCK and ATOMIC are both correct. What is the difference?** ROW_LOCK locks the sale before its inserts, and ATOMIC only at the last step. Both keep the lock until the commit, so with ATOMIC each buyer holds it for less time.

### Phase 4: pay and expire

- **Why does the payment check `expires_at > now()` as well as the status?** The expiry job runs once a second. In between, an order can be overdue and still say RESERVED.
- **How do we know a callback really comes from the gateway?** It carries an HMAC signature made with a shared secret over the time and the exact body. It is refused if it is wrong or older than 5 minutes.
- **Why does the expiry query differ from the one in the spec?** The spec locked the orders first and the sale second, and ROW_LOCK does it the other way round. A test showed the deadlock, so both now lock the sale first.

### Phase 5: buyer screens

- **Why does the countdown use the server's time?** The buyer's clock may be wrong. The page works out the difference from `serverTime` in each answer.
- **When does the browser forget a request ID?** Only after a definite answer. After a lost connection it sends the same ID again, so a retry can't buy a second unit.
- **Why is someone else's order a 404 and not a 403?** A 403 would confirm that the order exists.

### Phase 6: race demo

- **How do you know the race isn't faked?** It runs the shop's own reservation code. The unit number is the stock value the strategy read, and the server compares the recorded results with the orders in the database before it saves the race.
- **Why does the race have its own 10 connections?** 100 race buyers would otherwise take connections away from shoppers.
- **How does only one race run at a time, even with two servers?** A running race is a row without a result, and a unique index allows one such row.

### Phase 7: admin and dashboard

- **How is "Oversold by" calculated?** Held plus paid orders minus the total stock, counted from the orders table and never below 0.
- **Why don't the results use the dashboard's latency?** The server can't see the time a request spends on the network or waiting to be accepted. k6 measures what the buyer feels.
- **What does the `loadtest` profile turn on?** Endpoints that create test sales and hand out login tokens for test buyers. That is why it must be off in public.

### Phase 8: results

- **Why the median of 3 runs?** One unlucky run can't change it, and picking the best run would be cheating.
- **Why show sales and refusals apart?** 99 of 100 answers are refusals, so an overall number says almost nothing about sales.
- **Why can't you say "this handles N users in production"?** k6, the service and the database shared one laptop. The numbers compare the strategies with each other.
- **REDIS is the fastest, so why do its sales take longer than with ATOMIC?** With only 100 buyers, a sale takes about 100 ms with either one, so the gate isn't slow. In the rush, about 20,000 refusals a second compete with the sales for the same computer.

### Phase 9: Redis

- **Why can a mistake in Redis never oversell?** Redis only turns buyers away. Everyone it lets through still runs the ATOMIC reservation in PostgreSQL.
- **Why a Lua script?** Redis runs a script as one step. With separate commands, two buyers could both see one free place.
- **What happens if the app crashes after Redis said yes?** Redis lists a buyer without an order. A check every 10 seconds compares both lists and repairs a difference it sees twice in a row.

### Phase 10: queue

- **What happens to a request whose worker dies?** Redis keeps it as delivered but not acknowledged. After 10 seconds another worker takes it over.
- **Why is it harmless to handle a request twice?** Its request ID is already in the database, so the second time returns the same order.
- **What does a queue cost?** The buyer waits longer and has to ask for the result. In return, a rush can't take all database connections, because each worker uses one.

### Phase 11: big sale

- **Why does ATOMIC manage only about 450 sales a second?** Every sale changes the same row and keeps it locked until its commit is on disk. So sales finish one after another, about 2 ms each. Turning off the wait for the disk made it about 4 times faster, which proves the cause.
- **Why not simply turn that wait off?** After a power cut, PostgreSQL could forget the last orders although the buyers were already told they had a unit.
- **What happens if one request in a batch fails?** The transaction undoes the whole batch, and the worker handles each request alone. Nobody was answered yet, because answers go out only after the commit.

### Phase 12: three servers

- **A server dies after the commit but before the answer. What does the buyer get?** They send the same request ID again, and any server finds the saved order.
- **Why can QUEUE buyers wait up to about 15 seconds?** The dead worker's requests are taken over after 10 seconds, and the check for them runs every 5 seconds.
- **Would 10 servers sell faster?** Not with ATOMIC: all of them still wait for the same row. That is why batching helps and more servers don't.

## The Spring ideas in this project

- **Bean and constructor injection:** Spring creates one object of each class marked `@Component`, `@Service` or `@RestController`. It passes each one the objects named in its constructor. You never call `new OrderService(...)` yourself.
- **`@Configuration` and `@Bean`:** for objects that need some setup code. Spring calls the `@Bean` method once and shares the result. ([ReservationConfig](../backend/src/main/java/com/flashsale/reservation/ReservationConfig.java))
- **`@RestController`:** a class whose methods answer web requests. `@PathVariable` reads a value from the address, `@RequestHeader` from a header, and `@RequestBody` turns the JSON body into a Java object.
- **`@RestControllerAdvice`:** one place that turns exceptions into answers, so every error has the same JSON shape. ([ErrorHandler](../backend/src/main/java/com/flashsale/common/ErrorHandler.java))
- **Security filter chain:** every request passes through it before it reaches a controller. It checks the token and the role. ([SecurityConfig](../backend/src/main/java/com/flashsale/common/SecurityConfig.java))
- **JdbcClient:** sends the SQL you write and turns rows into records. Values go in as named parameters, so nobody can smuggle SQL into them.
- **Connection pool (HikariCP):** opening a database connection is slow, so 10 stay open and requests borrow them. If all are busy, the next request waits.
- **`@Transactional`:** Spring starts a transaction before the method, commits after it, and rolls back if it throws. It works only when another object calls the method, which is why `ExpiryJob` is a class of its own.
- **`TransactionTemplate`:** the same, but written in code. The reservation uses it because the race runs the same class on a different connection pool.
- **`@Scheduled`:** runs a method again and again in the background, for example the expiry job every second. A small thread pool runs these jobs, so a slow one doesn't stop the others.
- **`@Profile("loadtest")`:** the class exists only when that profile is switched on. Without it, the test endpoints answer 404.
- **Events and `@TransactionalEventListener`:** one class announces "this hold ended", and another reacts. This listener runs only after the transaction commits, so Redis never hears about something that was rolled back.
- **`@Value` and application.yml:** settings come from environment variables, with defaults in the file.
- **`@SpringBootTest` and Testcontainers:** the tests start the whole application with a real, temporary PostgreSQL and Redis in Docker.

## The resume line

> Built a flash-sale service in Java and PostgreSQL that handled 10,000 purchase attempts for 100 units with 0 oversold, where the naive version oversold by 1,021. Raised throughput on a single hot row from 448 to 3,223 sales per second by batching queued orders into one transaction, and lost no order when 1 of 3 servers was killed mid-sale.

These are medians of 3 runs, and the load test ran on the same laptop as the service. Say so if someone asks.

448 is ATOMIC and 3,223 is QUEUE with batches, both with 10,000 buyers for 10,000 units. The price of QUEUE is that a buyer waits for a worker, and up to about 15 seconds if that worker dies.

The three strategy classes will draw most of the questions, and the agent wrote them. A good way to make them yours: delete the body of each `takeUnit` method, write it again from memory, and run `./mvnw test -Dtest=ReservationTest` until it passes.
