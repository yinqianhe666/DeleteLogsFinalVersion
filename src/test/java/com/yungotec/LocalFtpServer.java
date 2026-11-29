package com.yungotec;

import java.io.BufferedReader;
import java.io.BufferedWriter;
import java.io.IOException;
import java.io.InputStreamReader;
import java.io.OutputStreamWriter;
import java.net.InetAddress;
import java.net.ServerSocket;
import java.net.Socket;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;

/** A real, loopback-only FTP control/data peer; no device or external server is used. */
final class LocalFtpServer implements AutoCloseable {
    enum Failure { DROP_BEFORE_DELETE, DROP_AFTER_DELETE, SILENT_AFTER_DELETE, DROP_DURING_LIST, MALFORMED_LIST, TEMPORARY, DENIED }

    private final ServerSocket listener;
    private final InetAddress bindAddress;
    private final ExecutorService workers = Executors.newCachedThreadPool(r -> {
        Thread thread = new Thread(r, "LocalFtpServer");
        thread.setDaemon(true);
        return thread;
    });
    private final Set<Socket> controls = ConcurrentHashMap.newKeySet();
    private final Map<String, Boolean> tree = new ConcurrentHashMap<>();
    private final Map<String, Injection> injections = new ConcurrentHashMap<>();
    private final Set<String> deniedListings = ConcurrentHashMap.newKeySet();
    private final Map<String, AtomicInteger> deleteAttempts = new ConcurrentHashMap<>();
    private final Map<String, AtomicInteger> deleteSuccesses = new ConcurrentHashMap<>();
    private final Map<String, AtomicInteger> recreateAfterDelete = new ConcurrentHashMap<>();
    private final List<String> commands = new CopyOnWriteArrayList<>();
    private final AtomicInteger sessions = new AtomicInteger();
    private final AtomicInteger activeSessions = new AtomicInteger();
    private final AtomicInteger maxSessions = new AtomicInteger();
    private final AtomicInteger logSequence = new AtomicInteger();
    private volatile boolean closed;
    private volatile String typeNoise = "";
    private volatile int typeReplyCode = 200;
    private volatile int temporaryTypeReplyCode = 421;
    private final AtomicInteger temporaryTypeFailures = new AtomicInteger();
    private final AtomicInteger typeDisconnects = new AtomicInteger();
    private volatile String continuouslyGeneratedDirectory;
    private final AtomicInteger generatedRounds = new AtomicInteger();
    private volatile boolean rejectLogin;

    LocalFtpServer() throws IOException {
        this("127.0.0.1");
    }

    LocalFtpServer(String address) throws IOException {
        bindAddress = InetAddress.getByName(address);
        if (!bindAddress.isLoopbackAddress()) throw new IllegalArgumentException("FTP tests may bind loopback addresses only");
        tree.put("/", true);
        listener = new ServerSocket(0, 16, bindAddress);
        workers.execute(this::accept);
    }

    int port() { return listener.getLocalPort(); }
    String host() { return bindAddress.getHostAddress(); }
    int sessions() { return sessions.get(); }
    int activeSessions() { return activeSessions.get(); }
    int maxSessions() { return maxSessions.get(); }
    List<String> commands() { return List.copyOf(commands); }
    int attempts(String path) { return deleteAttempts.getOrDefault(path, new AtomicInteger()).get(); }
    int successfulDeletes(String path) { return deleteSuccesses.getOrDefault(path, new AtomicInteger()).get(); }
    int totalDeleteAttempts() { return deleteAttempts.values().stream().mapToInt(AtomicInteger::get).sum(); }
    boolean exists(String path) { return tree.containsKey(normalize(path)); }
    long fileCount() { return tree.values().stream().filter(directory -> !directory).count(); }
    void typeNoise(String noise) { typeNoise = noise; }
    void typeReplyCode(int code) { typeReplyCode = code; }
    void failTypeTemporarily(int times, int code) { temporaryTypeReplyCode = code; temporaryTypeFailures.set(times); }
    void disconnectBeforeTypeReply(int times) { typeDisconnects.set(times); }
    void rejectLogin() { rejectLogin = true; }
    void denyListing(String path) { deniedListings.add(normalize(path)); }
    void generateLogsOnEveryEmptyListing(String path) { generateLogsOnEmptyListing(path, Integer.MAX_VALUE); }
    void generateLogsOnEmptyListing(String path, int times) {
        continuouslyGeneratedDirectory = normalize(path);
        generatedRounds.set(times);
    }
    void recreateAfterDelete(String path, int times) { recreateAfterDelete.put(normalize(path), new AtomicInteger(times)); }

    void directory(String path) {
        path = normalize(path);
        if (!path.equals("/")) directory(parent(path));
        tree.put(path, true);
    }

    void file(String path) {
        path = normalize(path);
        directory(parent(path));
        tree.put(path, false);
    }

    void inject(String path, Failure failure, int times) {
        injections.put(normalize(path), new Injection(failure, new AtomicInteger(times)));
    }

    private void accept() {
        while (!closed) {
            try {
                Socket control = listener.accept();
                controls.add(control);
                int id = sessions.incrementAndGet();
                maxSessions.accumulateAndGet(activeSessions.incrementAndGet(), Math::max);
                workers.execute(() -> serve(control, id));
            } catch (IOException e) {
                if (!closed) throw new IllegalStateException(e);
            }
        }
    }

    private void serve(Socket control, int id) {
        ServerSocket passive = null;
        String cwd = "/";
        try (control;
             BufferedReader input = new BufferedReader(new InputStreamReader(control.getInputStream(), StandardCharsets.UTF_8));
             BufferedWriter output = new BufferedWriter(new OutputStreamWriter(control.getOutputStream(), StandardCharsets.UTF_8))) {
            reply(output, "220 Local FTP test peer");
            String line;
            while ((line = input.readLine()) != null) {
                int separator = line.indexOf(' ');
                String command = (separator < 0 ? line : line.substring(0, separator)).toUpperCase(Locale.ROOT);
                String argument = separator < 0 ? "" : line.substring(separator + 1);
                commands.add(id + " " + command + (command.equals("PASS") ? "" : " " + argument));
                String path = normalize(argument.startsWith("/") ? argument : cwd + "/" + argument);
                switch (command) {
                    case "USER" -> reply(output, "331 Password required");
                    case "PASS" -> reply(output, rejectLogin ? "530 Login incorrect" : "230 Logged in");
                    case "TYPE" -> {
                        if (typeDisconnects.getAndDecrement() > 0) { control.setSoLinger(true, 0); return; }
                        output.write(typeNoise);
                        if (temporaryTypeFailures.getAndDecrement() > 0) {
                            reply(output, temporaryTypeReplyCode + " Temporary FTP initialization failure");
                            return;
                        }
                        reply(output, typeReplyCode + (typeReplyCode == 200 ? " Switching to Binary mode." : " FTP mode rejected"));
                    }
                    case "SYST" -> reply(output, "215 UNIX Type: L8");
                    case "FEAT" -> reply(output, "211 No extensions");
                    case "OPTS", "NOOP" -> reply(output, "200 OK");
                    case "PWD", "XPWD" -> reply(output, "257 \"" + cwd + "\" is the current directory");
                    case "CWD" -> {
                        if (Boolean.TRUE.equals(tree.get(path)) && !deniedListings.contains(path)) {
                            cwd = path;
                            reply(output, "250 Directory changed");
                        } else reply(output, "550 No such directory or permission denied");
                    }
                    case "CDUP" -> { cwd = parent(cwd); reply(output, "250 Directory changed"); }
                    case "PASV", "EPSV" -> {
                        if (passive != null) passive.close();
                        passive = new ServerSocket(0, 1, bindAddress);
                        passive.setSoTimeout(3000);
                        int port = passive.getLocalPort();
                        reply(output, command.equals("PASV")
                                ? "227 Entering Passive Mode (" + host().replace('.', ',') + "," + port / 256 + "," + port % 256 + ")"
                                : "229 Entering Extended Passive Mode (|||" + port + "|)");
                    }
                    case "LIST", "NLST", "MLSD" -> {
                        if (deniedListings.contains(path)) { reply(output, "550 Permission denied"); break; }
                        if (!tree.containsKey(path)) { reply(output, "550 No such file or directory"); break; }
                        if (passive == null) { reply(output, "425 Use PASV first"); break; }
                        if (path.equals(continuouslyGeneratedDirectory) && children(path).isEmpty() && generatedRounds.getAndDecrement() > 0) {
                            file(path + "/log_generated_" + logSequence.incrementAndGet());
                        }
                        reply(output, "150 Opening data connection");
                        try (Socket data = passive.accept();
                             BufferedWriter listing = new BufferedWriter(new OutputStreamWriter(data.getOutputStream(), StandardCharsets.UTF_8))) {
                            List<String> paths = Boolean.TRUE.equals(tree.get(path)) ? children(path) : List.of(path);
                            Injection listingInjection = injections.get(path);
                            boolean dropListing = listingInjection != null && listingInjection.failure == Failure.DROP_DURING_LIST
                                    && listingInjection.remaining.getAndDecrement() > 0;
                            boolean malformedListing = listingInjection != null && listingInjection.failure == Failure.MALFORMED_LIST
                                    && listingInjection.remaining.getAndDecrement() > 0;
                            if (malformedListing) listing.write("unparseable nonempty directory entry\r\n");
                            int emitted = 0;
                            for (String child : paths) {
                                if (malformedListing) break;
                                if (command.equals("NLST")) listing.write(name(child) + "\r\n");
                                else if (command.equals("MLSD")) listing.write("type=" + (tree.get(child) ? "dir" : "file") + ";size=1; " + name(child) + "\r\n");
                                else listing.write((tree.get(child) ? "drwxr-xr-x" : "-rw-r--r--") + " 1 user group 1 Jan 01 2026 " + name(child) + "\r\n");
                                if (dropListing && ++emitted >= Math.max(1, paths.size() / 2)) {
                                    listing.flush();
                                    control.setSoLinger(true, 0);
                                    return;
                                }
                            }
                        }
                        passive.close();
                        passive = null;
                        reply(output, "226 Transfer complete");
                    }
                    case "DELE", "RMD", "XRMD" -> {
                        deleteAttempts.computeIfAbsent(path, ignored -> new AtomicInteger()).incrementAndGet();
                        Injection injection = injections.get(path);
                        Failure failure = injection != null && injection.remaining.getAndDecrement() > 0 ? injection.failure : null;
                        if (failure == Failure.DROP_BEFORE_DELETE) { control.setSoLinger(true, 0); return; }
                        if (failure == Failure.DENIED) { reply(output, "550 Permission denied"); break; }
                        if (failure == Failure.TEMPORARY) { reply(output, "450 Temporary file unavailable"); break; }
                        boolean directory = !command.equals("DELE");
                        if (!tree.containsKey(path)) { reply(output, "550 No such file or directory"); break; }
                        if (directory != tree.get(path)) { reply(output, "550 Wrong file type"); break; }
                        if (directory && !children(path).isEmpty()) { reply(output, "550 Directory not empty"); break; }
                        tree.remove(path);
                        deleteSuccesses.computeIfAbsent(path, ignored -> new AtomicInteger()).incrementAndGet();
                        AtomicInteger recreations = recreateAfterDelete.get(path);
                        if (!directory && recreations != null && recreations.getAndDecrement() > 0) file(path);
                        if (failure == Failure.DROP_AFTER_DELETE) { control.setSoLinger(true, 0); return; }
                        if (failure != Failure.SILENT_AFTER_DELETE) reply(output, "250 Deleted");
                    }
                    case "SIZE" -> reply(output, Boolean.FALSE.equals(tree.get(path)) ? "213 1" : "550 No such file");
                    case "MLST" -> {
                        if (!tree.containsKey(path)) reply(output, "550 No such file or directory");
                        else {
                            reply(output, "250-Listing");
                            reply(output, " type=" + (tree.get(path) ? "dir" : "file") + ";size=1; " + path);
                            reply(output, "250 End");
                        }
                    }
                    case "QUIT" -> { reply(output, "221 Goodbye"); return; }
                    default -> reply(output, "502 Unsupported command");
                }
            }
        } catch (IOException ignored) {
            // An intentional disconnect, a timed-out test client, or fixture shutdown.
        } finally {
            if (passive != null) try { passive.close(); } catch (IOException ignored) { }
            controls.remove(control);
            activeSessions.decrementAndGet();
        }
    }

    private List<String> children(String path) {
        List<String> children = new ArrayList<>();
        for (String candidate : tree.keySet()) if (!candidate.equals("/") && parent(candidate).equals(path)) children.add(candidate);
        children.sort(Comparator.naturalOrder());
        return children;
    }

    private static void reply(BufferedWriter output, String text) throws IOException {
        output.write(text + "\r\n");
        output.flush();
    }

    private static String normalize(String path) {
        path = path.replaceAll("/+", "/");
        if (!path.startsWith("/")) path = "/" + path;
        while (path.length() > 1 && path.endsWith("/")) path = path.substring(0, path.length() - 1);
        return path;
    }

    private static String parent(String path) {
        int slash = path.lastIndexOf('/');
        return slash <= 0 ? "/" : path.substring(0, slash);
    }

    private static String name(String path) { return path.substring(path.lastIndexOf('/') + 1); }
    private record Injection(Failure failure, AtomicInteger remaining) { }

    @Override public void close() throws IOException {
        closed = true;
        listener.close();
        for (Socket control : controls) try { control.close(); } catch (IOException ignored) { }
        workers.shutdownNow();
        try { workers.awaitTermination(3, TimeUnit.SECONDS); }
        catch (InterruptedException e) { Thread.currentThread().interrupt(); }
    }
}
