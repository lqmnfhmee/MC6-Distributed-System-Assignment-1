import java.io.Serializable;

/**
 * Describes one search server's share of the overall search: which
 * contiguous sub-range [rangeStart, rangeEnd) of the FULL keyspace that
 * server is responsible for, and how many local worker threads it should
 * use to scan it. Sent from the Coordinator to a SearchServer over RMI, so
 * it must be Serializable.
 */
public class SearchTask implements Serializable {
    private static final long serialVersionUID = 1L;

    private final String targetHash;
    private final int passwordLength;
    private final long rangeStart; // inclusive, index into the FULL keyspace
    private final long rangeEnd;   // exclusive
    private final int numThreads;  // worker threads this server should use internally
    private final int serverId;    // 0-based index of this server among the reachable servers

    public SearchTask(String targetHash, int passwordLength,
                       long rangeStart, long rangeEnd,
                       int numThreads, int serverId) {
        this.targetHash = targetHash;
        this.passwordLength = passwordLength;
        this.rangeStart = rangeStart;
        this.rangeEnd = rangeEnd;
        this.numThreads = numThreads;
        this.serverId = serverId;
    }

    public String getTargetHash() { return targetHash; }
    public int getPasswordLength() { return passwordLength; }
    public long getRangeStart() { return rangeStart; }
    public long getRangeEnd() { return rangeEnd; }
    public int getNumThreads() { return numThreads; }
    public int getServerId() { return serverId; }

    public long size() { return rangeEnd - rangeStart; }
}
