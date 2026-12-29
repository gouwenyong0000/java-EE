import java.net.URI;
import java.net.http.*;
import java.time.Duration;

public class Client {
    private static final HttpClient CLIENT = HttpClient.newBuilder()
            .connectTimeout(Duration.ofSeconds(2))
            .build();

    static int count(String text) throws Exception {
        HttpRequest request = HttpRequest.newBuilder(URI.create("http://127.0.0.1:8765/count"))
                .timeout(Duration.ofSeconds(5))
                .header("Content-Type", "text/plain; charset=utf-8")
                .POST(HttpRequest.BodyPublishers.ofString(text))
                .build();
        HttpResponse<String> response = CLIENT.send(request, HttpResponse.BodyHandlers.ofString());
        if (response.statusCode() != 200) {
            throw new IllegalStateException("HTTP " + response.statusCode());
        }
        return Integer.parseInt(response.body().strip());
    }

    public static void main(String[] args) throws Exception {
        if (args.length == 0) {
            String sample = "A\uD83D\uDE00B";
            System.out.println("code points = " + sample.codePointCount(0, sample.length()));
            System.out.println("count = " + count(sample));
        }
        for (String text : args) {
            System.out.println("code points = " + text.codePointCount(0, text.length()));
            System.out.println("count = " + count(text));
        }
    }
}
