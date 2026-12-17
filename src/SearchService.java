import java.rmi.Remote;
import java.rmi.RemoteException;

/**
 * Remote interface implemented by each search server. The Coordinator
 * (client) looks this up via the RMI registry running on each server's
 * host:port.
 */
public interface SearchService extends Remote {

    /** Lightweight liveness check, used by the Coordinator before dispatching real work. */
    boolean ping() throws RemoteException;

    /**
     * Runs the assigned sub-range search using this server's own worker
     * threads. BLOCKS (this RMI call does not return) until the range is
     * exhausted, a match is found, or cancelSearch() is invoked from a
     * separate, concurrent RMI call while this one is still in flight.
     */
    SearchResult startSearch(SearchTask task) throws RemoteException;

    /**
     * Signals a currently-running startSearch() call on this server to stop
     * as soon as possible, because another server already found the
     * password. Returns immediately; does not wait for local worker threads
     * to actually exit.
     */
    void cancelSearch() throws RemoteException;
}
