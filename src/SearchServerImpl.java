import java.rmi.RemoteException;
import java.rmi.server.UnicastRemoteObject;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;

/**
 * RMI server-side implementation.
 *
 * Internally this is Assignment 1's SearchWorker / SearchRange threading
 * engine, completely UNMODIFIED - it is just wrapped so the Coordinator can
 * trigger it and cancel it remotely:
 *
 *  - startSearch() partitions THIS server's assigned sub-range across its
 *    own worker threads (reusing SearchRange.partition) and runs them
 *    exactly as MD5Search.java always did, using the same AtomicBoolean /
 *    AtomicReference / AtomicInteger coordination between local threads.
 *  - cancelSearch() is serviced by RMI on a DIFFERENT thread while
 *    startSearch() is still blocked running the local threads. It reaches
 *    into that in-flight search's own "found" flag and flips it true via
 *    compareAndSet - the exact same flag SearchWorker already polls every
 *    loop iteration - so every local worker thread stops on its very next
 *    check, with no change to SearchWorker.java required.
 */
public class SearchServerImpl extends UnicastRemoteObject implements SearchService {

    private static final long serialVersionUID = 1L;

    // The "found" flag belonging to whichever search is currently running on
    // this server, so a concurrent cancelSearch() call can reach it.
    private volatile AtomicBoolean currentFound = null;
    private volatile boolean cancelRequested = false;

    public SearchServerImpl() throws RemoteException {
        super();
    }

    @Override
    public boolean ping() throws RemoteException {
        return true;
    }

    // synchronized: this server only ever runs one task at a time, so a
    // second startSearch() call simply waits its turn rather than racing
    // the first. cancelSearch() is deliberately NOT synchronized on this
    // same lock, or it would block until startSearch() finished - which
    // would defeat the entire purpose of cancellation.
    @Override
    public synchronized SearchResult startSearch(SearchTask task) throws RemoteException {
        cancelRequested = false;

        long spaceSize = task.size();
        int nThreads = (int) Math.max(1, Math.min(task.getNumThreads(), Math.max(1, spaceSize)));

        // Partition THIS server's slice of the full keyspace across its own
        // worker threads, reusing Assignment 1's unmodified SearchRange
        // .partition(), then shift each resulting sub-range by this
        // server's starting offset into the full keyspace.
        SearchRange[] localRanges = SearchRange.partition(spaceSize, nThreads);
        SearchRange[] ranges = new SearchRange[localRanges.length];
        for (int i = 0; i < localRanges.length; i++) {
            ranges[i] = new SearchRange(localRanges[i].getThreadId(),
                    localRanges[i].getStartIndex() + task.getRangeStart(),
                    localRanges[i].getEndIndex() + task.getRangeStart());
        }

        AtomicBoolean found = new AtomicBoolean(false);
        AtomicReference<String> foundPassword = new AtomicReference<>(null);
        AtomicInteger foundThreadId = new AtomicInteger(-1);
        currentFound = found;

        Thread[] threads = new Thread[ranges.length];
        SearchWorker[] workers = new SearchWorker[ranges.length];

        long startTime = System.nanoTime();

        for (int i = 0; i < ranges.length; i++) {
            workers[i] = new SearchWorker(ranges[i], task.getTargetHash(), task.getPasswordLength(),
                    found, foundPassword, foundThreadId);
            threads[i] = new Thread(workers[i], "Server" + task.getServerId() + "-Worker-" + i);
            threads[i].start();
        }

        for (Thread t : threads) {
            try {
                t.join();
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
            }
        }

        long endTime = System.nanoTime();
        double elapsedSeconds = (endTime - startTime) / 1_000_000_000.0;
        currentFound = null;

        long totalChecked = 0;
        for (SearchWorker w : workers) {
            totalChecked += w.getCandidatesChecked();
        }

        if (foundPassword.get() != null) {
            return new SearchResult(task.getServerId(), SearchResult.Status.FOUND,
                    foundPassword.get(), foundThreadId.get(), totalChecked, elapsedSeconds, null);
        } else if (cancelRequested) {
            return new SearchResult(task.getServerId(), SearchResult.Status.CANCELLED,
                    null, -1, totalChecked, elapsedSeconds, null);
        } else {
            return new SearchResult(task.getServerId(), SearchResult.Status.NOT_FOUND,
                    null, -1, totalChecked, elapsedSeconds, null);
        }
    }

    @Override
    public void cancelSearch() throws RemoteException {
        cancelRequested = true;
        AtomicBoolean f = currentFound;
        if (f != null) {
            f.compareAndSet(false, true);
        }
    }
}
