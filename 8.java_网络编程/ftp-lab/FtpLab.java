import java.io.*;
import java.net.*;
import static java.nio.charset.StandardCharsets.US_ASCII;

// Local fixture for FtpDownload. No filesystem access or real authentication.
public class FtpLab {
    static ServerSocket listen(int port) throws IOException {
        return new ServerSocket(port, 4, InetAddress.getByName("127.0.0.1"));
    }

    static void session(Socket control) throws IOException {
        control.setSoTimeout(20000);
        var in = new BufferedReader(new InputStreamReader(control.getInputStream(), US_ASCII));
        var out = new PrintWriter(control.getOutputStream(), true, US_ASCII);
        out.print("220-Local FTP lab\r\n220 Ready\r\n");
        out.flush();
        try (ServerSocket data = listen(0)) {
            data.setSoTimeout(5000);
            String cmd;
            while ((cmd = in.readLine()) != null) {
                String reply;
                if (cmd.startsWith("USER ")) reply = "331 Password required";
                else if (cmd.startsWith("PASS ")) reply = "230 Logged in";
                else if (cmd.equals("TYPE I")) reply = "200 Binary";
                else if (cmd.startsWith("SIZE ")) reply = "213 65536";
                else if (cmd.equals("EPSV"))
                    reply = "229 Entering Extended Passive Mode (|||" + data.getLocalPort() + "|)";
                else if (cmd.startsWith("RETR ")) {
                    try (Socket client = data.accept()) {
                        String name = cmd.substring(5);
                        if (!name.matches("(ok|cut|short)\\.bin")) {
                            reply = "550 Read denied";
                        } else {
                            out.print("150 Opening binary connection\r\n");
                            out.flush();
                            byte[] bytes = new byte[name.equals("ok.bin") ? 65536 : 8192];
                            for (int i = 0; i < bytes.length; i++) bytes[i] = (byte)i;
                            client.getOutputStream().write(bytes);
                            reply = name.equals("cut.bin") ? "426 Transfer aborted" : "226 Complete";
                        }
                    }
                } else if (cmd.equals("QUIT")) reply = "221 Bye";
                else reply = "500 Unsupported";
                out.print(reply + "\r\n");
                out.flush();
                if (cmd.equals("QUIT")) return;
            }
        }
    }

    public static void main(String[] args) throws IOException {
        try (ServerSocket server = listen(2121)) {
            System.out.println("Listening on 127.0.0.1:2121");
            while (true) {
                try (Socket control = server.accept()) { session(control); }
                catch (IOException e) { System.err.println(e); }
            }
        }
    }
}
