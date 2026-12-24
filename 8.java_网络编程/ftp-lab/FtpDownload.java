import java.io.*;
import java.net.*;
import java.nio.file.*;
import java.util.regex.*;
import static java.nio.charset.StandardCharsets.US_ASCII;

// JDK 17. Plain FTP, EPSV, one binary transfer per session.
public class FtpDownload {
    private final BufferedReader in;
    private final OutputStream out;

    FtpDownload(Socket control) throws IOException {
        in = new BufferedReader(new InputStreamReader(control.getInputStream(), US_ASCII));
        out = control.getOutputStream();
    }

    static Socket connect(InetSocketAddress address) throws IOException {
        Socket s = new Socket();
        try {
            s.connect(address, 5000);
            s.setSoTimeout(15000);
            return s;
        } catch (IOException e) {
            s.close();
            throw e;
        }
    }

    String line() throws IOException {
        String s = in.readLine();
        if (s == null) throw new EOFException("Control connection closed");
        System.out.println("S> " + s);
        return s;
    }

    String reply(int... allowed) throws IOException {
        String s = line();
        if (!s.matches("[0-9]{3}[ -].*")) throw new IOException("Bad reply: " + s);
        String code = s.substring(0, 3);
        if (s.charAt(3) == '-') {
            do { s = line(); } while (!s.startsWith(code + " "));
        }
        for (int n : allowed) if (n == Integer.parseInt(code)) return s;
        throw new IOException("Unexpected reply: " + s);
    }

    String command(String cmd, int... allowed) throws IOException {
        if (!cmd.matches("[ -~]+")) throw new IOException("Use printable ASCII only");
        System.out.println("C> " + (cmd.startsWith("PASS ") ? "PASS ***" : cmd));
        out.write((cmd + "\r\n").getBytes(US_ASCII));
        out.flush();
        return reply(allowed);
    }

    void download(InetAddress peer, String remote, Path target) throws IOException {
        command("TYPE I", 200);
        String size = command("SIZE " + remote, 213, 500, 502, 504, 550);
        long expected = size.startsWith("213 ") ? Long.parseLong(size.substring(4).trim()) : -1;
        String epsv = command("EPSV", 229);
        Matcher m = Pattern.compile("\\((.)(?:\\1){2}([0-9]{1,5})\\1\\)").matcher(epsv);
        if (!m.find()) throw new IOException("Invalid EPSV reply");
        int port = Integer.parseInt(m.group(2));
        if (port < 1 || port > 65535) throw new IOException("Invalid port");
        System.out.println("Data endpoint: " + peer + ":" + port);
        Path part = Files.createTempFile(target.getParent(), "ftp-", ".part");
        try {
            long count;
            try (Socket data = connect(new InetSocketAddress(peer, port));
                 OutputStream file = Files.newOutputStream(part)) {
                command("RETR " + remote, 125, 150);
                count = data.getInputStream().transferTo(file);
                System.out.println("Received " + count + " bytes, expected " + expected);
            }
            reply(226, 250);
            if (expected >= 0 && count != expected) throw new IOException("Size mismatch");
            Files.move(part, target);
            System.out.println("Saved " + target);
        } finally {
            Files.deleteIfExists(part);
        }
    }

    public static void main(String[] args) throws IOException {
        if (args.length != 5) {
            System.err.println("Usage: java FtpDownload.java host port user remote local");
            System.exit(2);
        }
        Path target = Path.of(args[4]).toAbsolutePath();
        if (Files.exists(target)) throw new FileAlreadyExistsException(target.toString());
        try (Socket s = connect(new InetSocketAddress(args[0], Integer.parseInt(args[1])))) {
            FtpDownload ftp = new FtpDownload(s);
            ftp.reply(220);
            if (ftp.command("USER " + args[2], 230, 331).startsWith("331")) {
                String pass = System.getenv("FTP_PASS");
                if (pass == null) throw new IOException("Set FTP_PASS first");
                ftp.command("PASS " + pass, 230);
            }
            ftp.download(s.getInetAddress(), args[3], target);
            try { ftp.command("QUIT", 221); }
            catch (IOException e) { System.err.println("QUIT warning: " + e); }
        }
    }
}
