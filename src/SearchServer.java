import java.rmi.registry.LocateRegistry;
import java.rmi.registry.Registry;

/**
 * Launcher for one search server.
 *
 * Usage:
 *   java SearchServer <port>
 *
 * Run one of these per server in the experiment:
 *  - Config A (1 machine, 1 server): one SearchServer process.
 *  - Config B (1 machine, 2 servers): two SearchServer processes on the
 *    same machine, DIFFERENT ports (e.g. 1099 and 1100).
 *  - Config C (2 physical machines, 1 server each): one SearchServer
 *    process on each machine (same or different port on each - the
 *    Coordinator is told the host:port of each).
 */
public class SearchServer {

    public static final String SERVICE_NAME = "SearchService";

    public static void main(String[] args) {
        if (args.length != 1) {
            System.err.println("Usage: java SearchServer <port>");
            return;
        }

        int port;
        try {
            port = Integer.parseInt(args[0].trim());
        } catch (NumberFormatException e) {
            System.err.println("Error: port must be an integer.");
            return;
        }
        if (port < 1 || port > 65535) {
            System.err.println("Error: port must be between 1 and 65535.");
            return;
        }

        try {
            SearchServerImpl impl = new SearchServerImpl();
            Registry registry = LocateRegistry.createRegistry(port);
            registry.rebind(SERVICE_NAME, impl);
            System.out.println("Search server ready on port " + port + " (service name: " + SERVICE_NAME + ")");
            System.out.println("Waiting for tasks from a Coordinator. Press Ctrl+C to stop.");
        } catch (Exception e) {
            System.err.println("Error: could not start search server on port " + port + ": " + e.getMessage());
        }
    }
}
