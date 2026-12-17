import java.io.Serializable;

/**
 * Outcome of one server's search over its assigned sub-range, sent back to
 * the Coordinator over RMI.
 *
 * Status meanings (this is the found / exhausted / incomplete distinction
 * the Coordinator needs to report overall):
 *  - FOUND      : this server's workers found the password.
 *  - NOT_FOUND  : this server scanned its ENTIRE assigned range and did not
 *                 find a match (a genuine, exhaustive negative result).
 *  - CANCELLED  : this server stopped early because ANOTHER server already
 *                 found the password; its own range was not fully exhausted.
 *  - ERROR      : this server could not be reached, or failed mid-search
 *                 (e.g. the process died). Its range was not confirmed
 *                 either way.
 */
public class SearchResult implements Serializable {
    private static final long serialVersionUID = 1L;

    public enum Status { FOUND, NOT_FOUND, CANCELLED, ERROR }

    private final int serverId;
    private final Status status;
    private final String password;      // non-null only when status == FOUND
    private final int workerThreadId;   // local worker thread id within the server, -1 unless FOUND
    private final long candidatesChecked;
    private final double elapsedSeconds; // server-local wall time for this task
    private final String errorMessage;   // non-null only when status == ERROR

    public SearchResult(int serverId, Status status, String password,
                         int workerThreadId, long candidatesChecked,
                         double elapsedSeconds, String errorMessage) {
        this.serverId = serverId;
        this.status = status;
        this.password = password;
        this.workerThreadId = workerThreadId;
        this.candidatesChecked = candidatesChecked;
        this.elapsedSeconds = elapsedSeconds;
        this.errorMessage = errorMessage;
    }

    public int getServerId() { return serverId; }
    public Status getStatus() { return status; }
    public String getPassword() { return password; }
    public int getWorkerThreadId() { return workerThreadId; }
    public long getCandidatesChecked() { return candidatesChecked; }
    public double getElapsedSeconds() { return elapsedSeconds; }
    public String getErrorMessage() { return errorMessage; }

    @Override
    public String toString() {
        switch (status) {
            case FOUND:
                return "Server " + serverId + ": FOUND \"" + password + "\" (worker thread " + workerThreadId
                        + ", " + candidatesChecked + " candidates, " + String.format("%.4f", elapsedSeconds) + "s)";
            case CANCELLED:
                return "Server " + serverId + ": CANCELLED (" + candidatesChecked
                        + " candidates checked before stopping, " + String.format("%.4f", elapsedSeconds) + "s)";
            case ERROR:
                return "Server " + serverId + ": ERROR (" + errorMessage + ")";
            default:
                return "Server " + serverId + ": NOT_FOUND (" + candidatesChecked
                        + " candidates, exhausted its range, " + String.format("%.4f", elapsedSeconds) + "s)";
        }
    }
}
