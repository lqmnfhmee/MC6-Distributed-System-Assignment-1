import java.rmi.registry.LocateRegistry;
import java.rmi.registry.Registry;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CompletionService;
import java.util.concurrent.ExecutorCompletionService;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;

/**
 * Client / coordinator for the distributed MD5 brute-force search.
 *
 * Usage:
 *   java Coordinator <hash> <passwordLength> <threadsPerServer> <host1:port1> [<host2:port2> ...]
 *
 * Examples:
 *   Config A (1 server, 1 machine, 6 threads):
 *     java Coordinator a7897b68a0645cd54c92fcf496934eb9 2 6 localhost:1099
 *
 *   Config B (2 servers, same machine, 5 threads each -> 10 total):
 *     java Coordinator a7897b68a0645cd54c92fcf496934eb9 2 5 localhost:1099 localhost:1100
 *
 *   Config C (2 servers, 2 physical machines, 5 threads each):
 *     java Coordinator a7897b68a0645cd54c92fcf496934eb9 2 5 192.168.1.10:1099 192.168.1.11:1099
 *
 * Experiment 2 (equal TOTAL threads, different topology) is just a matter
 * of choosing threadsPerServer and the server list so the product matches,
 * e.g. 1x10 vs 2x5: run once with one server at 10 threads, again with two
 * servers at 5 threads each.
 */
public class Coordinator {

    public static void main(String[] args) {
        if (args.length < 4) {
            System.err.println("Usage: java Coordinator <hash> <passwordLength> <threadsPerServer> <host1:port1> [<host2:port2> ...]");
            return;
        }

        // ---- 1. Validate CLI inputs (same rules as Assignment 1's MD5Search) ----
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
        if (passwordLength < 1 || passwordLength > 6) {
            System.err.println("Error: password length must be between 1 and 6 for this assignment.");
            return;
        }

        int threadsPerServer;
        try {
            threadsPerServer = Integer.parseInt(args[2].trim());
        } catch (NumberFormatException e) {
            System.err.println("Error: threads-per-server must be an integer.");
            return;
        }
        if (threadsPerServer < 1 || threadsPerServer > 10) {
            System.err.println("Error: threads-per-server must be between 1 and 10.");
            return;
        }

        List<String> serverAddrs = new ArrayList<>();
        for (int i = 3; i < args.length; i++) {
            serverAddrs.add(args[i].trim());
        }
        if (serverAddrs.isEmpty()) {
            System.err.println("Error: at least one server (host:port) must be given.");
            return;
        }

        // ---- 2. Pre-flight: look up and ping every server; keep only the reachable ones ----
        List<String> reachableAddrs = new ArrayList<>();
        List<SearchService> reachableStubs = new ArrayList<>();

        for (String addr : serverAddrs) {
            try {
                String[] parts = addr.split(":");
                if (parts.length != 2) {
                    throw new IllegalArgumentException("expected host:port");
                }
                String host = parts[0];
                int port = Integer.parseInt(parts[1]);

                Registry registry = LocateRegistry.getRegistry(host, port);
                SearchService stub = (SearchService) registry.lookup(SearchServer.SERVICE_NAME);
                stub.ping();

                reachableAddrs.add(addr);
                reachableStubs.add(stub);
                System.out.println("[OK]   " + addr + " is up.");
            } catch (Exception e) {
                System.err.println("[SKIP] " + addr + " unreachable (" + e.getClass().getSimpleName()
                        + (e.getMessage() != null ? ": " + e.getMessage() : "") + ").");
            }
        }

        if (reachableStubs.isEmpty()) {
            System.err.println("Error: no search servers are reachable. Aborting.");
            return;
        }
        if (reachableStubs.size() < serverAddrs.size()) {
            System.out.println("Continuing with " + reachableStubs.size() + " of " + serverAddrs.size()
                    + " requested server(s).");
        }

        // ---- 3. Partition the full keyspace across the reachable servers ----
        long totalSpace = MD5Crack.totalSearchSpace(passwordLength);
        SearchRange[] serverRanges = SearchRange.partition(totalSpace, reachableStubs.size());

        System.out.println("Target hash         : " + targetHash);
        System.out.println("Password length     : " + passwordLength);
        System.out.println("Threads per server  : " + threadsPerServer);
        System.out.println("Search space size   : " + totalSpace);
        for (int i = 0; i < reachableStubs.size(); i++) {
            System.out.println("  Server " + i + " (" + reachableAddrs.get(i) + "): " + serverRanges[i]);
        }

        // ---- 4. Dispatch all searches concurrently ----
        ExecutorService pool = Executors.newFixedThreadPool(reachableStubs.size());
        CompletionService<SearchResult> completion = new ExecutorCompletionService<>(pool);

        long startTime = System.nanoTime();

        for (int i = 0; i < reachableStubs.size(); i++) {
            final SearchService stub = reachableStubs.get(i);
            final SearchRange range = serverRanges[i];
            final int serverId = i;
            final SearchTask task = new SearchTask(targetHash, passwordLength,
                    range.getStartIndex(), range.getEndIndex(), threadsPerServer, serverId);

            completion.submit(() -> {
                try {
                    return stub.startSearch(task);
                } catch (Exception e) {
                    // A server that was reachable at pre-flight but dies or
                    // drops mid-search lands here instead of crashing the
                    // Coordinator.
                    return new SearchResult(serverId, SearchResult.Status.ERROR, null, -1, 0L, 0.0,
                            e.getClass().getSimpleName() + (e.getMessage() != null ? ": " + e.getMessage() : ""));
                }
            });
        }

        // ---- 5. Collect results as they arrive; cancel the rest on first FOUND ----
        SearchResult winner = null;
        long winnerReceivedNanos = -1;
        List<SearchResult> allResults = new ArrayList<>();
        boolean anyError = false;
        int expected = reachableStubs.size();

        for (int received = 0; received < expected; received++) {
            SearchResult r;
            try {
                Future<SearchResult> done = completion.take();
                r = done.get();
            } catch (Exception e) {
                r = new SearchResult(-1, SearchResult.Status.ERROR, null, -1, 0L, 0.0, e.getMessage());
            }
            allResults.add(r);
            System.out.println("  " + r);

            if (r.getStatus() == SearchResult.Status.ERROR) {
                anyError = true;
            }

            if (r.getStatus() == SearchResult.Status.FOUND && winner == null) {
                winner = r;
                winnerReceivedNanos = System.nanoTime();
                for (int i = 0; i < reachableStubs.size(); i++) {
                    if (i == r.getServerId()) continue;
                    try {
                        reachableStubs.get(i).cancelSearch();
                    } catch (Exception ignored) {
                        // That server may already be finishing up or may itself
                        // be unreachable now - either way we keep collecting.
                    }
                }
            }
        }

        long endTime = System.nanoTime();
        double elapsedSeconds = (endTime - startTime) / 1_000_000_000.0;
        pool.shutdown();

        // ---- 6. Final report ----
        System.out.println();
        if (winner != null) {
            System.out.println("Password found       : " + winner.getPassword());
            System.out.println("Found by server      : " + winner.getServerId() + " (" + reachableAddrs.get(winner.getServerId()) + ")");
            System.out.println("Found by thread ID   : " + winner.getWorkerThreadId());
        } else if (anyError) {
            System.out.println("Result               : INCOMPLETE - one or more servers failed before the full");
            System.out.println("                        search space was covered. Password NOT confirmed absent.");
        } else {
            System.out.println("Password NOT found within the given search space (exhausted).");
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
}
