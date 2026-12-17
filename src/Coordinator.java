import java.rmi.registry.LocateRegistry;
import java.rmi.registry.Registry;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.concurrent.CompletionService;
import java.util.concurrent.ExecutorCompletionService;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.ThreadFactory;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import java.util.concurrent.atomic.AtomicInteger;

/**
 * Client / coordinator for the distributed MD5 brute-force search.
 *
 * Usage:
 * java Coordinator <hash> <passwordLength> <threadsPerServer> <host1:port1>
 * [<host2:port2>]
 *
 * Optional timeout configuration via JVM system properties:
 * -Dsearch.timeoutSeconds=600 Max wall time to wait for a search to complete
 * (default: 600s)
 * -Dpreflight.timeoutSeconds=5 Max time per server for registry lookup + ping
 * (default: 5s)
 * -Dcancel.timeoutSeconds=10 Max time to wait for cancellation acknowledgements
 * (default: 10s)
 *
 * Examples:
 * Config A (1 server, 1 machine, 6 threads):
 * java Coordinator a7897b68a0645cd54c92fcf496934eb9 2 6 localhost:1099
 *
 * Config B (2 servers, same machine, 5 threads each -> 10 total):
 * java Coordinator a7897b68a0645cd54c92fcf496934eb9 2 5 localhost:1099
 * localhost:1100
 *
 * Config C (2 servers, 2 physical machines, 5 threads each):
 * java Coordinator a7897b68a0645cd54c92fcf496934eb9 2 5 192.168.1.10:1099
 * 192.168.1.11:1099
 *
 * Demonstrating bounded timeout (e.g., 5-second limit):
 * java -Dsearch.timeoutSeconds=5 Coordinator <hash> 5 2 localhost:1099
 * localhost:1100
 */
public class Coordinator {

    private static final int MIN_SERVERS = 1;
    private static final int MAX_SERVERS = 2;
    private static final int MIN_THREADS = 1;
    private static final int MAX_THREADS = 10;
    private static final int MIN_LENGTH = 1;
    private static final int MAX_LENGTH = 6;

    private static final int DEFAULT_SEARCH_TIMEOUT_SECONDS = 600;
    private static final int DEFAULT_PREFLIGHT_TIMEOUT_SECONDS = 5;
    private static final int DEFAULT_CANCEL_TIMEOUT_SECONDS = 10;

    private static class ServerEndpoint {
        final String rawAddress;
        final String host;
        final int port;

        ServerEndpoint(String rawAddress, String host, int port) {
            this.rawAddress = rawAddress;
            this.host = host;
            this.port = port;
        }
    }

    public static void main(String[] args) {
        if (args.length < 4) {
            System.err.println(
                    "Usage: java Coordinator <hash> <passwordLength> <threadsPerServer> <host1:port1> [<host2:port2>]");
            return;
        }

        // ---- 1. Validate CLI inputs and timeout settings ----
        String targetHash = args[0].trim().toLowerCase();
        if (!targetHash.matches("[0-9a-f]{32}")) {
            System.err.println("Error: hash value must be a 32-character hexadecimal MD5 hash.");
            return;
        }

        int passwordLength;
        try {
            passwordLength = Integer.parseInt(args[1].trim());
        } catch (NumberFormatException e) {
            System.err.println("Error: password length must be an integer.");
            return;
        }
        if (passwordLength < MIN_LENGTH || passwordLength > MAX_LENGTH) {
            System.err.println("Error: password length must be between " + MIN_LENGTH + " and " + MAX_LENGTH
                    + " for this assignment.");
            return;
        }

        int threadsPerServer;
        try {
            threadsPerServer = Integer.parseInt(args[2].trim());
        } catch (NumberFormatException e) {
            System.err.println("Error: threads-per-server must be an integer.");
            return;
        }
        if (threadsPerServer < MIN_THREADS || threadsPerServer > MAX_THREADS) {
            System.err
                    .println("Error: threads-per-server must be between " + MIN_THREADS + " and " + MAX_THREADS + ".");
            return;
        }

        int serverCount = args.length - 3;
        if (serverCount < MIN_SERVERS || serverCount > MAX_SERVERS) {
            System.err.println("Error: number of servers must be between " + MIN_SERVERS + " and " + MAX_SERVERS
                    + " (received " + serverCount + ").");
            return;
        }

        List<ServerEndpoint> endpoints = new ArrayList<>();
        Set<String> seenEndpoints = new HashSet<>();
        for (int i = 3; i < args.length; i++) {
            String raw = args[i].trim();
            ServerEndpoint endpoint = parseEndpoint(raw);
            if (endpoint == null) {
                System.err
                        .println("Error: invalid server address '" + raw + "' (expected host:port with port 1-65535).");
                return;
            }
            String normalized = endpoint.host.toLowerCase() + ":" + endpoint.port;
            if (!seenEndpoints.add(normalized)) {
                System.err.println("Error: duplicate server address specified: " + raw);
                return;
            }
            endpoints.add(endpoint);
        }

        int searchTimeoutSeconds;
        int preflightTimeoutSeconds;
        int cancelTimeoutSeconds;
        try {
            searchTimeoutSeconds = parsePositiveIntProperty("search.timeoutSeconds", DEFAULT_SEARCH_TIMEOUT_SECONDS);
            preflightTimeoutSeconds = parsePositiveIntProperty("preflight.timeoutSeconds",
                    DEFAULT_PREFLIGHT_TIMEOUT_SECONDS);
            cancelTimeoutSeconds = parsePositiveIntProperty("cancel.timeoutSeconds", DEFAULT_CANCEL_TIMEOUT_SECONDS);
        } catch (IllegalArgumentException e) {
            System.err.println("Error: " + e.getMessage());
            return;
        }

        // Configure bounded RMI TCP socket timeouts before any registry/stub calls.
        configureRmiSocketTimeouts(preflightTimeoutSeconds, searchTimeoutSeconds);

        // ---- 2. Bounded pre-flight: look up and ping every server; keep only
        // reachable ones ----
        List<String> reachableAddrs = new ArrayList<>();
        List<SearchService> reachableStubs = new ArrayList<>();

        ExecutorService preflightPool = Executors.newFixedThreadPool(
                endpoints.size(), daemonThreadFactory("Coordinator-Preflight-"));

        for (ServerEndpoint ep : endpoints) {
            Future<SearchService> check = preflightPool.submit(() -> {
                Registry registry = LocateRegistry.getRegistry(ep.host, ep.port);
                SearchService stub = (SearchService) registry.lookup(SearchServer.SERVICE_NAME);
                stub.ping();
                return stub;
            });

            try {
                SearchService stub = check.get(preflightTimeoutSeconds, TimeUnit.SECONDS);
                reachableAddrs.add(ep.rawAddress);
                reachableStubs.add(stub);
                System.out.println("[OK]   " + ep.rawAddress + " is up.");
            } catch (TimeoutException e) {
                check.cancel(true);
                System.err.println("[SKIP] " + ep.rawAddress + " timed out after " + preflightTimeoutSeconds
                        + "s during pre-flight.");
            } catch (Exception e) {
                Throwable cause = (e.getCause() != null) ? e.getCause() : e;
                System.err.println("[SKIP] " + ep.rawAddress + " unreachable (" + cause.getClass().getSimpleName()
                        + (cause.getMessage() != null ? ": " + cause.getMessage() : "") + ").");
            }
        }
        preflightPool.shutdownNow();

        if (reachableStubs.isEmpty()) {
            System.err.println("Error: no search servers are reachable. Aborting.");
            return;
        }
        if (reachableStubs.size() < endpoints.size()) {
            System.out.println("Continuing with " + reachableStubs.size() + " of " + endpoints.size()
                    + " requested server(s).");
        }

        // ---- 3. Partition the full keyspace across the reachable servers ----
        long totalSpace = MD5Crack.totalSearchSpace(passwordLength);
        SearchRange[] serverRanges = SearchRange.partition(totalSpace, reachableStubs.size());

        System.out.println("Target hash         : " + targetHash);
        System.out.println("Password length     : " + passwordLength);
        System.out.println("Threads per server  : " + threadsPerServer);
        System.out.println("Search timeout      : " + searchTimeoutSeconds + " seconds");
        System.out.println("Search space size   : " + totalSpace);
        for (int i = 0; i < reachableStubs.size(); i++) {
            System.out.println("  Server " + i + " (" + reachableAddrs.get(i) + "): " + serverRanges[i]);
        }

        // ---- 4. Dispatch all searches concurrently ----
        int expected = reachableStubs.size();
        ExecutorService searchPool = Executors.newFixedThreadPool(
                expected, daemonThreadFactory("Coordinator-Search-"));
        ExecutorService cancelPool = Executors.newFixedThreadPool(
                expected, daemonThreadFactory("Coordinator-Cancel-"));
        CompletionService<SearchResult> completion = new ExecutorCompletionService<>(searchPool);

        @SuppressWarnings("unchecked")
        Future<SearchResult>[] taskFutures = new Future[expected];
        boolean[] finished = new boolean[expected];

        long startTime = System.nanoTime();
        long searchDeadlineNanos = startTime + TimeUnit.SECONDS.toNanos(searchTimeoutSeconds);

        for (int i = 0; i < expected; i++) {
            final SearchService stub = reachableStubs.get(i);
            final SearchRange range = serverRanges[i];
            final int serverId = i;
            final SearchTask task = new SearchTask(targetHash, passwordLength,
                    range.getStartIndex(), range.getEndIndex(), threadsPerServer, serverId);

            taskFutures[i] = completion.submit(() -> {
                try {
                    return stub.startSearch(task);
                } catch (Exception e) {
                    // A server that was reachable at pre-flight but dies or
                    // drops mid-search lands here instead of crashing the Coordinator.
                    return new SearchResult(serverId, SearchResult.Status.ERROR, null, -1, 0L, 0.0,
                            e.getClass().getSimpleName() + (e.getMessage() != null ? ": " + e.getMessage() : ""));
                }
            });
        }

        // ---- 5. Collect results with bounded waiting; cancel remaining tasks on match
        // or timeout ----
        SearchResult winner = null;
        long winnerReceivedNanos = -1L;
        long cancelAckDeadlineNanos = -1L;
        List<SearchResult> allResults = new ArrayList<>();
        boolean anyError = false;
        boolean timedOut = false;
        boolean cancelAckTimedOut = false;

        int received = 0;
        while (received < expected) {
            long activeDeadlineNanos = (winner == null)
                    ? searchDeadlineNanos
                    : Math.min(searchDeadlineNanos, cancelAckDeadlineNanos);
            long remainingNanos = activeDeadlineNanos - System.nanoTime();

            Future<SearchResult> done = null;
            if (remainingNanos > 0) {
                try {
                    done = completion.poll(remainingNanos, TimeUnit.NANOSECONDS);
                } catch (InterruptedException e) {
                    Thread.currentThread().interrupt();
                    anyError = true;
                    cancelUnfinishedServers(reachableStubs, finished, -1, cancelPool, cancelTimeoutSeconds, true);
                    cancelPendingFutures(taskFutures, finished);
                    break;
                }
            }

            if (done == null) {
                if (winner == null) {
                    // Bounded wait expired before all servers completed.
                    timedOut = true;
                    System.err.println("  [TIMEOUT] Search exceeded " + searchTimeoutSeconds
                            + "s limit. Cancelling remaining server task(s)...");
                    cancelUnfinishedServers(reachableStubs, finished, -1, cancelPool, cancelTimeoutSeconds, true);
                    cancelPendingFutures(taskFutures, finished);

                    for (int i = 0; i < expected; i++) {
                        if (!finished[i]) {
                            SearchResult timeoutRes = new SearchResult(
                                    i, SearchResult.Status.ERROR, null, -1, 0L, searchTimeoutSeconds,
                                    "Timed out after " + searchTimeoutSeconds + "s");
                            allResults.add(timeoutRes);
                            System.out.println("  " + timeoutRes);
                        }
                    }
                } else {
                    // Password already found, but remaining server(s) did not acknowledge
                    // cancellation in time.
                    cancelAckTimedOut = true;
                    System.err.println("  [WARN] Remaining server(s) did not acknowledge cancellation within "
                            + cancelTimeoutSeconds + "s.");
                    cancelPendingFutures(taskFutures, finished);
                }
                break;
            }

            SearchResult r;
            try {
                r = done.get();
            } catch (Exception e) {
                r = new SearchResult(-1, SearchResult.Status.ERROR, null, -1, 0L, 0.0,
                        e.getClass().getSimpleName() + (e.getMessage() != null ? ": " + e.getMessage() : ""));
            }

            received++;
            if (r.getServerId() >= 0 && r.getServerId() < expected) {
                finished[r.getServerId()] = true;
            }
            allResults.add(r);
            System.out.println("  " + r);

            if (r.getStatus() == SearchResult.Status.ERROR) {
                anyError = true;
            }

            if (r.getStatus() == SearchResult.Status.FOUND && winner == null) {
                winner = r;
                winnerReceivedNanos = System.nanoTime();
                cancelAckDeadlineNanos = winnerReceivedNanos + TimeUnit.SECONDS.toNanos(cancelTimeoutSeconds);
                // Dispatch cancellation asynchronously so a hung peer cannot block result
                // collection.
                cancelUnfinishedServers(reachableStubs, finished, r.getServerId(), cancelPool, cancelTimeoutSeconds,
                        false);
            }
        }

        long endTime = System.nanoTime();
        double elapsedSeconds = (endTime - startTime) / 1_000_000_000.0;
        searchPool.shutdownNow();
        cancelPool.shutdownNow();

        // ---- 6. Final report ----
        System.out.println();
        if (winner != null) {
            System.out.println("Password found       : " + winner.getPassword());
            System.out.println("Found by server      : " + winner.getServerId() + " ("
                    + reachableAddrs.get(winner.getServerId()) + ")");
            System.out.println("Found by thread ID   : " + winner.getWorkerThreadId());
            if (cancelAckTimedOut) {
                System.out.println("Cancellation note    : One or more peers did not acknowledge cancellation within "
                        + cancelTimeoutSeconds + "s.");
            }
        } else if (timedOut) {
            System.out.println("Result               : INCOMPLETE - search timed out after " + searchTimeoutSeconds
                    + " seconds before the full search space was covered. Password NOT confirmed absent.");
        } else if (anyError) {
            System.out.println("Result               : INCOMPLETE - one or more servers failed before the full");
            System.out.println("                        search space was covered. Password NOT confirmed absent.");
        } else {
            System.out.println("Password NOT found within the given search space (exhausted).");
        }

        if (winner != null && winnerReceivedNanos > 0) {
            double resultLatency = (winnerReceivedNanos - startTime) / 1_000_000_000.0;
            System.out.printf("Result latency       : %.4f seconds%n", resultLatency);
        }
        System.out.printf("Total execution time : %.4f seconds%n", elapsedSeconds);

        if (winner != null && winnerReceivedNanos > 0) {
            double terminationDelay = (endTime - winnerReceivedNanos) / 1_000_000_000.0;
            System.out.printf("Termination delay    : %.4f seconds%n", terminationDelay);
        }

        long totalChecked = 0;
        for (SearchResult r : allResults) {
            totalChecked += r.getCandidatesChecked();
        }
        System.out.println("Total candidates checked across all servers: " + totalChecked);
    }

    private static ServerEndpoint parseEndpoint(String raw) {
        int colonIdx = raw.lastIndexOf(':');
        if (colonIdx <= 0 || colonIdx == raw.length() - 1) {
            return null;
        }
        String host = raw.substring(0, colonIdx).trim();
        String portStr = raw.substring(colonIdx + 1).trim();
        if (host.isEmpty()) {
            return null;
        }
        try {
            int port = Integer.parseInt(portStr);
            if (port < 1 || port > 65535) {
                return null;
            }
            return new ServerEndpoint(raw, host, port);
        } catch (NumberFormatException e) {
            return null;
        }
    }

    private static int parsePositiveIntProperty(String propName, int defaultValue) {
        String raw = System.getProperty(propName);
        if (raw == null || raw.trim().isEmpty()) {
            return defaultValue;
        }
        try {
            int value = Integer.parseInt(raw.trim());
            if (value < 1) {
                throw new IllegalArgumentException(propName + " must be a positive integer (got " + raw + ").");
            }
            return value;
        } catch (NumberFormatException e) {
            throw new IllegalArgumentException(propName + " must be a positive integer (got '" + raw + "').");
        }
    }

    private static void configureRmiSocketTimeouts(int preflightTimeoutSeconds, int searchTimeoutSeconds) {
        long connectMs = Math.min((long) preflightTimeoutSeconds * 1000L, Integer.MAX_VALUE);
        long responseMs = Math.min(((long) searchTimeoutSeconds + 5L) * 1000L, Integer.MAX_VALUE);

        setPropertyIfAbsent("sun.rmi.transport.connectionTimeout", String.valueOf(connectMs));
        setPropertyIfAbsent("sun.rmi.transport.tcp.handshakeTimeout", String.valueOf(connectMs));
        setPropertyIfAbsent("sun.rmi.transport.tcp.responseTimeout", String.valueOf(responseMs));
    }

    private static void setPropertyIfAbsent(String key, String value) {
        if (System.getProperty(key) == null) {
            System.setProperty(key, value);
        }
    }

    private static void cancelUnfinishedServers(
            List<SearchService> stubs,
            boolean[] finished,
            int excludeServerId,
            ExecutorService cancelPool,
            int cancelTimeoutSeconds,
            boolean waitForDispatch) {

        List<Future<?>> cancelCalls = new ArrayList<>();
        for (int i = 0; i < stubs.size(); i++) {
            if (i == excludeServerId || finished[i]) {
                continue;
            }
            final SearchService stub = stubs.get(i);
            cancelCalls.add(cancelPool.submit(() -> {
                try {
                    stub.cancelSearch();
                } catch (Exception ignored) {
                    // Server may already be finishing or unreachable.
                }
            }));
        }

        if (waitForDispatch && !cancelCalls.isEmpty()) {
            long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(Math.min(cancelTimeoutSeconds, 5));
            for (Future<?> f : cancelCalls) {
                long rem = deadline - System.nanoTime();
                if (rem <= 0) {
                    f.cancel(true);
                    continue;
                }
                try {
                    f.get(rem, TimeUnit.NANOSECONDS);
                } catch (Exception ignored) {
                    f.cancel(true);
                }
            }
        }
    }

    private static void cancelPendingFutures(Future<SearchResult>[] futures, boolean[] finished) {
        for (int i = 0; i < futures.length; i++) {
            if (!finished[i] && futures[i] != null) {
                futures[i].cancel(true);
            }
        }
    }

    private static ThreadFactory daemonThreadFactory(String prefix) {
        AtomicInteger counter = new AtomicInteger(0);
        return r -> {
            Thread t = new Thread(r, prefix + counter.getAndIncrement());
            t.setDaemon(true);
            return t;
        };
    }
}
