package edu.mailpractice;

import edu.mailpractice.Domain.Account;
import org.slf4j.*;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.SmartLifecycle;
import org.springframework.stereotype.Component;
import java.io.*;
import java.net.*;
import java.nio.charset.StandardCharsets;
import java.util.*;
import java.util.concurrent.*;

/** Educational SMTP submission server: a bounded, line-oriented protocol state machine. */
@Component
public class SmtpServer implements SmartLifecycle {
    private static final Logger LOG = LoggerFactory.getLogger(SmtpServer.class);
    public static final int MAX_MESSAGE = 16 * 1024 * 1024;
    private final AuthService auth;
    private final MailService mail;
    private final int configuredPort;
    private final String bindAddress;
    private volatile boolean running;
    private ServerSocket listener;
    private final Set<Socket> sockets = ConcurrentHashMap.newKeySet();
    private final ThreadPoolExecutor workers = new ThreadPoolExecutor(8, 16, 30, TimeUnit.SECONDS,
        new ArrayBlockingQueue<>(32), runnable -> { Thread t = new Thread(runnable, "smtp-session"); t.setDaemon(true); return t; });
    public SmtpServer(AuthService auth, MailService mail, @Value("${mail-system.smtp.port}") int port,
        @Value("${mail-system.smtp.bind-address}") String bindAddress) {
        this.auth = auth; this.mail = mail; this.configuredPort = port; this.bindAddress = bindAddress;
    }
    public int port() { return listener == null ? configuredPort : listener.getLocalPort(); }
    @Override public void start() {
        try {
            listener = new ServerSocket(); listener.bind(new InetSocketAddress(bindAddress, configuredPort), 32); running = true;
            Thread acceptor = new Thread(this::accept, "smtp-accept"); acceptor.setDaemon(true); acceptor.start();
            LOG.info("SMTP listening on {}:{} (local submission only)", bindAddress, port());
        } catch (IOException error) { throw new IllegalStateException("Cannot bind SMTP listener", error); }
    }
    private void accept() {
        while (running) try {
            Socket socket = listener.accept(); socket.setSoTimeout(30_000); sockets.add(socket);
            try { workers.execute(() -> handle(socket)); }
            catch (RejectedExecutionException busy) { reply(socket.getOutputStream(), "421 Too many connections"); sockets.remove(socket); socket.close(); }
        } catch (IOException error) { if (running) LOG.warn("SMTP accept failed: {}", error.getClass().getSimpleName()); }
    }
    private void handle(Socket socket) {
        try (socket) {
            InputStream input = new BufferedInputStream(socket.getInputStream()); OutputStream out = socket.getOutputStream();
            reply(out, "220 " + auth.domain() + " ESMTP Practice Mail");
            boolean greeted = false; Account user = null; String sender = null; List<String> recipients = new ArrayList<>(); int failures = 0;
            while (running) {
                byte[] lineBytes = line(input, 4096); if (lineBytes == null) break;
                String line = new String(lineBytes, StandardCharsets.US_ASCII);
                int split = line.indexOf(' '); String verb = (split < 0 ? line : line.substring(0, split)).toUpperCase(Locale.ROOT);
                String arg = split < 0 ? "" : line.substring(split + 1).strip();
                switch (verb) {
                    case "EHLO", "HELO" -> {
                        if (arg.isBlank()) { reply(out, "501 Hostname required"); break; }
                        greeted = true; user = null; sender = null; recipients.clear();
                        if (verb.equals("EHLO")) reply(out, "250-" + auth.domain() + "\r\n250-SIZE " + MAX_MESSAGE + "\r\n250 AUTH PLAIN LOGIN");
                        else reply(out, "250 " + auth.domain());
                    }
                    case "AUTH" -> {
                        if (!greeted || sender != null) { reply(out, "503 Bad command sequence"); break; }
                        if (user != null) { reply(out, "503 Already authenticated"); break; }
                        try {
                            String[] parts = arg.split("\\s+", 2); String login; String secret;
                            if (parts[0].equalsIgnoreCase("PLAIN")) {
                                String encoded;
                                if (parts.length == 2) encoded = parts[1];
                                else { reply(out, "334 "); encoded = asciiLine(input); }
                                String[] values = new String(Base64.getDecoder().decode(encoded), StandardCharsets.UTF_8).split("\u0000", -1);
                                if (values.length != 3 || (!values[0].isEmpty() && !values[0].equals(values[1]))) throw ApiError.bad("Invalid AUTH");
                                login = values[1]; secret = values[2];
                            } else if (parts[0].equalsIgnoreCase("LOGIN")) {
                                if (parts.length == 2) login = decode(parts[1]);
                                else { reply(out, "334 VXNlcm5hbWU6"); login = decode(asciiLine(input)); }
                                reply(out, "334 UGFzc3dvcmQ6"); secret = decode(asciiLine(input));
                            } else { reply(out, "504 Unsupported authentication mechanism"); break; }
                            user = auth.smtpAuthenticate(login, secret); reply(out, "235 Authentication successful");
                        } catch (IllegalArgumentException | ApiError error) {
                            reply(out, "535 Authentication failed"); if (++failures >= 3) return;
                        }
                    }
                    case "MAIL" -> {
                        if (!greeted) { reply(out, "503 Send EHLO first"); break; }
                        if (user == null) { reply(out, "530 Authentication required"); break; }
                        if (sender != null) { reply(out, "503 Transaction already started"); break; }
                        try {
                            String address = envelope(arg, "FROM:");
                            if (!user.email.equals(auth.address(address))) { reply(out, "553 Sender must match authenticated account"); break; }
                            sender = user.email; recipients.clear(); reply(out, "250 Sender accepted");
                        } catch (ApiError error) { reply(out, "501 Invalid sender syntax"); }
                    }
                    case "RCPT" -> {
                        if (sender == null) { reply(out, "503 Send MAIL first"); break; }
                        if (recipients.size() >= 20) { reply(out, "452 Too many recipients"); break; }
                        try {
                            String target = mail.recipient(envelope(arg, "TO:")).email;
                            if (!recipients.contains(target)) recipients.add(target); reply(out, "250 Recipient accepted");
                        } catch (ApiError error) { reply(out, "550 Unknown or unavailable local recipient"); }
                    }
                    case "DATA" -> {
                        if (!arg.isEmpty()) { reply(out, "501 DATA takes no arguments"); break; }
                        if (sender == null || recipients.isEmpty()) { reply(out, "503 MAIL and RCPT required"); break; }
                        reply(out, "354 End with <CRLF>.<CRLF>");
                        ByteArrayOutputStream data = new ByteArrayOutputStream(); boolean oversized = false;
                        while (true) {
                            byte[] part = line(input, MAX_MESSAGE + 1); if (part == null) return;
                            if (part.length == 1 && part[0] == '.') break;
                            int offset = part.length > 0 && part[0] == '.' ? 1 : 0;
                            if (data.size() + part.length + 2 > MAX_MESSAGE) oversized = true;
                            if (!oversized) { data.write(part, offset, part.length - offset); data.write('\r'); data.write('\n'); }
                        }
                        if (oversized) reply(out, "552 Message exceeds size limit");
                        else try {
                            mail.deliver(user.id, sender, List.copyOf(recipients), data.toByteArray());
                            reply(out, "250 Message stored"); LOG.info("SMTP delivered to {} local recipient(s)", recipients.size());
                        } catch (ApiError error) { reply(out, "554 Invalid message"); }
                        catch (Exception error) { LOG.error("SMTP persistence failed: {}", error.getClass().getSimpleName()); reply(out, "451 Temporary delivery failure"); }
                        sender = null; recipients.clear();
                    }
                    case "RSET" -> { sender = null; recipients.clear(); reply(out, "250 Transaction reset"); }
                    case "NOOP" -> reply(out, "250 OK");
                    case "QUIT" -> { reply(out, "221 Goodbye"); return; }
                    default -> reply(out, "502 Command not implemented");
                }
            }
        } catch (SocketTimeoutException error) { LOG.debug("SMTP session timed out"); }
        catch (IOException error) { LOG.debug("SMTP disconnected: {}", error.getClass().getSimpleName()); }
        finally { sockets.remove(socket); }
    }
    private static String envelope(String arg, String prefix) {
        if (!arg.regionMatches(true, 0, prefix, 0, prefix.length())) throw ApiError.bad("Invalid envelope");
        String tail = arg.substring(prefix.length()).strip(); int end = tail.indexOf('>');
        if (!tail.startsWith("<") || end < 2) throw ApiError.bad("Invalid envelope");
        String rest = tail.substring(end + 1).strip();
        if (!rest.isEmpty() && !rest.matches("(?i)SIZE=\\d+")) throw ApiError.bad("Unsupported parameter");
        return tail.substring(1, end);
    }
    private static String asciiLine(InputStream in) throws IOException {
        byte[] value = line(in, 4096); if (value == null) throw new EOFException(); return new String(value, StandardCharsets.US_ASCII);
    }
    private static String decode(String value) { return new String(Base64.getDecoder().decode(value), StandardCharsets.UTF_8); }
    static byte[] line(InputStream in, int limit) throws IOException {
        ByteArrayOutputStream buffer = new ByteArrayOutputStream(); int previous = -1;
        while (true) {
            int value = in.read();
            if (value < 0) { if (buffer.size() == 0) return null; throw new EOFException("Incomplete line"); }
            if (previous == '\r' && value == '\n') {
                byte[] bytes = buffer.toByteArray(); return Arrays.copyOf(bytes, bytes.length - 1);
            }
            if (value == '\n') throw new IOException("CRLF required");
            buffer.write(value); if (buffer.size() > limit) throw new IOException("Line too long"); previous = value;
        }
    }
    private static void reply(OutputStream out, String response) throws IOException {
        out.write((response + "\r\n").getBytes(StandardCharsets.US_ASCII)); out.flush();
    }
    @Override public void stop() {
        running = false;
        try { if (listener != null) listener.close(); } catch (IOException ignored) { }
        for (Socket socket : sockets) try { socket.close(); } catch (IOException ignored) { }
        workers.shutdownNow();
    }
    @Override public boolean isRunning() { return running; }
}
