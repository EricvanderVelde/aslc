package asl;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.BufferedReader;
import java.io.IOException;
import java.io.Writer;
import java.net.Socket;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.junit.jupiter.api.io.TempDir;

/** The parking example as a service. */
@Timeout(value = 5, unit = TimeUnit.MINUTES)
class ServiceTest {
    private static final String FREE = "{\"operation\": \"Get_Free_Spaces\"}";
    private static final String ENTER = "{\"operation\": \"Car_At\", \"side\": \"ENTRANCE\", \"plate\": \"AA-11\"}";

    @TempDir
    Path directory;

    private final class Service implements AutoCloseable {
        final Process process;
        final Writer in;
        final BufferedReader out;

        Service() throws IOException {
            process = new ProcessBuilder("./service", "state.json").directory(directory.toFile())
                    .redirectError(directory.resolve("errors.txt").toFile()).start();
            in = process.outputWriter();
            out = process.inputReader();
        }

        String ask(String message) throws IOException {
            in.write(message + "\n");
            in.flush();
            return out.readLine();
        }

        int end() throws Exception {
            in.close();
            return process.waitFor();
        }

        @Override
        public void close() {
            process.destroyForcibly();
        }
    }

    private String errors() throws IOException {
        return Files.readString(directory.resolve("errors.txt"));
    }

    @Test
    void runsAsAService() throws Exception {
        Path example = Path.of("examples/parking");
        assertEquals(0, Main.run(new String[] {"--system", "parking_system", "-d", directory.toString(), example + "/garage/parking.slm",
            example + "/gate/gate.slm", example + "/motor/motor.slm", example + "/gate_motor.slb", example + "/gate_parking.slb"}));
        Cpp.Output build = Cpp.compile(directory, "-fsanitize=address,undefined", example.resolve("service.cpp").toAbsolutePath().toString(), "-I.",
                "parking.cpp", "gate.cpp", "motor.cpp", "gate_motor.cpp", "gate_parking.cpp", "-o", "service");
        assertEquals(0, build.status(), build::text);
        Files.copy(Path.of("src/test/resources/behaviour/closing.cpp"), directory.resolve("closing.cpp"));
        Cpp.Output closing = Cpp.compile(directory, "closing.cpp", "parking.cpp", "gate.cpp", "motor.cpp", "gate_motor.cpp", "gate_parking.cpp", "-o", "closing");
        assertEquals(0, closing.status(), closing::text);
        assertEquals("", Cpp.run(directory, List.of("./closing")).text());
        answersMessages();
        continuesTimers();
        wrongMessagesDoNotGiveTimersMoreTime();
        stopsOnSignal();
        refusesAWrongFile();
        servesHttp();
        checksTheNameOnTheNetwork();
        refusesAWrongAddress();
    }

    private void answersMessages() throws Exception {
        try (Service service = new Service()) {
            assertEquals("{\"result\": {\"spaces\": 2}}", service.ask(FREE));
            assertEquals("{\"id\": [1], \"result\": {\"spaces\": 2}}", service.ask("{\"id\": [1], \"operation\": \"Get_Free_Spaces\"}\r"));
            assertEquals("{\"event\": \"Refused\", \"number\": 1, \"plate\": \"XX\"}", service.ask(ENTER.replace("AA-11", "XX")));
            assertEquals("{\"result\": {}}", service.out.readLine());
            assertEquals("{\"error\": \"there is no operation Set_Up\"}", service.ask("{\"operation\": \"Set_Up\"}"));
            assertEquals("{\"error\": \"line 1: expected a value\"}", service.ask("\n \nhello"));
            assertEquals("{\"error\": \"the message is too long\"}", service.ask("x".repeat(3_000_000)));
            // Fails halfway, in the action.
            assertTrue(service.ask("{\"id\": 2, \"operation\": \"Pay\", \"plate\": \"AA-11\"}").startsWith("{\"id\": 2, \"error\": "));

            try (Service second = new Service()) {
                assertEquals(1, second.process.waitFor());
                assertTrue(errors().contains("state.json is used by another service"), errors());
            }
            assertEquals("{\"event\": \"Car_Parked\", \"plate\": \"AA-11\", \"space\": 1}", service.ask(ENTER));
            // The state is saved before the first line is written.
            assertTrue(Files.readString(directory.resolve("state.json")).contains("\"STAY\""));
            assertEquals("{\"result\": {}}", service.out.readLine());
            String exit = ENTER.replace("ENTRANCE", "EXIT");
            assertEquals("{\"event\": \"Exit_Refused\", \"number\": 2, \"plate\": \"AA-11\"}", service.ask(exit));
            assertEquals("{\"result\": {}}", service.out.readLine());
            // The last line has no end.
            service.in.write(FREE);
            service.in.close();
            assertEquals("{\"result\": {\"spaces\": 1}}", service.out.readLine());
            assertNull(service.out.readLine());
            assertEquals(0, service.process.waitFor());
        }
    }

    /** The barrier is open in the saved state. The motor needs service after this many cars, which it reports when it stops. */
    private void changeTimers(int milliseconds) throws IOException {
        Path file = directory.resolve("state.json");
        String state = Files.readString(file).replace("\"Cars_passed\": 1", "\"Cars_passed\": 5");
        String changed = state.replaceAll("\"milliseconds_left\": -?[0-9]+", "\"milliseconds_left\": " + milliseconds);
        assertFalse(state.equals(changed), state);
        Files.writeString(file, changed);
    }

    private void continuesTimers() throws Exception {
        changeTimers(300);
        Files.copy(directory.resolve("state.json"), directory.resolve("copy.json"));
        try (Service service = new Service()) {
            assertEquals("{\"event\": \"Service_Needed\", \"number\": 1}", service.out.readLine());
            assertEquals("{\"result\": {\"spaces\": 1}}", service.ask(FREE));
            assertEquals(0, service.end());
        }
    }

    private void wrongMessagesDoNotGiveTimersMoreTime() throws Exception {
        Files.move(directory.resolve("copy.json"), directory.resolve("state.json"), java.nio.file.StandardCopyOption.REPLACE_EXISTING);
        changeTimers(1000);
        try (Service service = new Service()) {
            boolean served = false;
            for (int i = 0; i < 15 && !served; i++) {
                Thread.sleep(200);
                String answer = service.ask("wrong");
                served = answer.contains("Service_Needed");
                assertTrue(served || answer.contains("error"), answer);
            }
            assertTrue(served);
        }
    }

    private void stopsOnSignal() throws Exception {
        try (Service service = new Service()) {
            assertEquals("{\"result\": {}}", service.ask("{\"operation\": \"Pay\", \"plate\": \"AA-11\"}"));
            assertEquals("{\"event\": \"Car_Left\", \"plate\": \"AA-11\", \"space\": 1}", service.ask(ENTER.replace("ENTRANCE", "EXIT")));
            assertEquals("{\"result\": {}}", service.out.readLine());
            service.process.destroy();  // SIGTERM
            assertEquals(0, service.process.waitFor(), errors());
        }
    }

    private void refusesAWrongFile() throws Exception {
        Files.writeString(directory.resolve("state.json"), "{}");
        try (Service service = new Service()) {
            assertEquals(1, service.process.waitFor());
            assertTrue(errors().contains("state.json: \"format\" is missing"), errors());
        }
        assertEquals("{}", Files.readString(directory.resolve("state.json")));
    }

    private Process http(String address, String file) throws IOException {
        return new ProcessBuilder("./service", "--http", address, file).directory(directory.toFile()).start();
    }

    /** Sends exactly this text, and gives the first line of the response. */
    private static String raw(int port, String text) throws IOException {
        try (var socket = new Socket("127.0.0.1", port)) {
            socket.getOutputStream().write(text.getBytes(StandardCharsets.US_ASCII));
            return new String(socket.getInputStream().readAllBytes(), StandardCharsets.UTF_8).lines().findFirst().orElse("");
        }
    }

    private static String post(HttpClient client, String url, String body, String... headers) throws Exception {
        var request = HttpRequest.newBuilder(URI.create(url)).POST(HttpRequest.BodyPublishers.ofString(body));
        if (headers.length > 0) {
            request.headers(headers);
        }
        var response = client.send(request.build(), HttpResponse.BodyHandlers.ofString());
        assertEquals("application/json", response.headers().firstValue("Content-Type").orElseThrow());
        return response.statusCode() + " " + response.body().strip();
    }

    private void servesHttp() throws Exception {
        Process process = http("0", "http.json");
        try (HttpClient client = HttpClient.newHttpClient()) {
            String started = process.errorReader().readLine();
            assertTrue(started.startsWith("listening on http://127.0.0.1:"), started);
            String url = started.substring("listening on ".length());
            int port = URI.create(url).getPort();
            var response = client.send(HttpRequest.newBuilder(URI.create(url + "/events")).build(), HttpResponse.BodyHandlers.ofInputStream());
            assertEquals("text/event-stream", response.headers().firstValue("Content-Type").orElseThrow());
            var events = new BufferedReader(new java.io.InputStreamReader(response.body(), StandardCharsets.UTF_8));

            assertEquals("200 {\"spaces\": 2}", post(client, url + "/Get_Free_Spaces", ""));
            assertEquals("404 {\"error\": \"there is no operation Set_Up\"}", post(client, url + "/Set_Up", "{}"));
            assertEquals("400 {\"error\": \"\\\"plate\\\" is missing\"}", post(client, url + "/Pay", "{}"));
            assertTrue(post(client, url + "/Pay", "[]").startsWith("400 "));
            assertTrue(post(client, url + "/Pay", "{\"operation\": \"Pay\"}").startsWith("400 "));
            assertTrue(post(client, url + "/Pay", "x".repeat(2_000_000)).startsWith("413 "));

            // A website cannot use the service through the browser of someone on this computer.
            String car = "{\"side\": \"ENTRANCE\", \"plate\": \"AA-11\"}";
            assertTrue(post(client, url + "/Car_At", car, "Origin", "http://example.com").startsWith("403 "));
            String request = "POST /Get_Free_Spaces HTTP/1.1\r\nHost: %s\r\n%s\r\n";
            assertEquals("HTTP/1.1 200 OK", raw(port, request.formatted("localhost:" + port, "")));
            assertEquals("HTTP/1.1 403 Forbidden", raw(port, request.formatted("example.com", "")));
            assertEquals("HTTP/1.1 403 Forbidden", raw(port, "POST /Get_Free_Spaces HTTP/1.1\r\n\r\n"));
            assertEquals("HTTP/1.1 400 Bad Request", raw(port, request.formatted("localhost", "Content-Length: -1\r\n")));
            assertEquals("HTTP/1.1 400 Bad Request", raw(port, request.formatted("localhost", "Content-Length: 1\r\nContent-Length: 2\r\n")));
            assertEquals("HTTP/1.1 411 Length Required", raw(port, request.formatted("localhost", "Transfer-Encoding: chunked\r\n")));
            assertEquals("HTTP/1.1 400 Bad Request", raw(port, "hello\r\n\r\n"));
            assertEquals("HTTP/1.1 405 Method Not Allowed", raw(port, request.replace("POST", "GET").formatted("localhost", "")));
            assertEquals("HTTP/1.1 431 Request Header Fields Too Large", raw(port, "x".repeat(20_000)));

            // The page, and the state of the model that it shows
            var page = client.send(HttpRequest.newBuilder(URI.create(url + "/")).build(), HttpResponse.BodyHandlers.ofString());
            assertEquals(Files.readString(Path.of("examples/parking/page.html")), page.body());
            assertEquals("text/html; charset=utf-8", page.headers().firstValue("Content-Type").orElseThrow());
            assertTrue(page.headers().firstValue("Content-Security-Policy").orElseThrow().contains("frame-ancestors 'none'"));
            assertTrue(post(client, url + "/", "").startsWith("405 "));
            var stream = client.send(HttpRequest.newBuilder(URI.create(url + "/events?state")).build(), HttpResponse.BodyHandlers.ofInputStream());
            var states = new BufferedReader(new java.io.InputStreamReader(stream.body(), StandardCharsets.UTF_8));
            assertEquals("event: state", states.readLine());
            String before = states.readLine();
            assertTrue(before.startsWith("data: {\"format\": \"asl-state\"") && !before.contains("AA-11\"}}, {\"object\": \"GARAGE"), before);
            assertEquals("", states.readLine());

            // Unfinished requests, and programs that stop waiting for events, do not block the others.
            List<Socket> sockets = new ArrayList<>();
            for (int i = 0; i < 40; i++) {
                var socket = new Socket("127.0.0.1", port);
                sockets.add(socket);
                socket.getOutputStream().write((i % 2 == 0 ? "POST /Pay HTTP/1.1\r\nHo" : "GET /events HTTP/1.1\r\nHost: localhost\r\n\r\n").getBytes(StandardCharsets.US_ASCII));
                if (i % 2 == 1) {
                    assertEquals('H', socket.getInputStream().read());
                    socket.setSoLinger(true, 0);  // Ends the connection abruptly.
                    socket.close();
                }
            }
            assertEquals("200 {}", post(client, url + "/Car_At", car));
            assertEquals("data: {\"event\": \"Car_Parked\", \"plate\": \"AA-11\", \"space\": 1}", events.readLine());
            assertEquals("", events.readLine());
            assertTrue(states.readLine().contains("Car_Parked"));
            assertEquals("", states.readLine());
            assertEquals("event: state", states.readLine());
            assertTrue(states.readLine().contains("\"STAY\""));
            assertEquals("", states.readLine());
            assertTrue(Files.readString(directory.resolve("http.json")).contains("\"STAY\""));
            for (Socket socket : sockets) {
                socket.close();
            }

            // Timers run while nobody sends anything: the motor starts to close the barrier after 5 seconds.
            Path file = directory.resolve("http.json");
            for (int i = 0; i < 100 && !Files.readString(file).contains("\"Closing\""); i++) {
                Thread.sleep(100);
            }
            assertTrue(Files.readString(file).contains("\"Closing\""));

            Process second = http(String.valueOf(port), "other.json");
            assertEquals(1, second.waitFor());
            assertTrue(second.errorReader().readLine().contains("cannot listen on 127.0.0.1:" + port));

            process.destroy();  // SIGTERM, while a program waits for events
            assertEquals(0, process.waitFor());
            assertNull(events.readLine());
            assertTrue(states.lines().toList().contains("event: state"));  // Changes by timers; until the end of the stream
        } finally {
            process.destroyForcibly();
        }
    }

    /** Other computers can use the name of this one, but a website cannot give it a name of its own. */
    private void checksTheNameOnTheNetwork() throws Exception {
        Process process = http("0.0.0.0:0", "network.json");
        try {
            int port = Integer.parseInt(process.errorReader().readLine().replaceFirst(".*:", ""));
            for (String host : List.of("192.168.1.20", "mypc", "mypc.local", "localhost")) {
                assertEquals("HTTP/1.1 200 OK", raw(port, "POST /Get_Free_Spaces HTTP/1.1\r\nHost: " + host + ":" + port + "\r\n\r\n"), host);
            }
            for (String host : List.of("example.com", "1.2.3.4.example.com", "")) {
                assertEquals("HTTP/1.1 403 Forbidden", raw(port, "POST /Get_Free_Spaces HTTP/1.1\r\nHost: " + host + "\r\n\r\n"), host);
            }
        } finally {
            process.destroyForcibly();
        }
    }

    private void refusesAWrongAddress() throws Exception {
        for (String address : List.of("http", "70000", "localhost:80", "127.0.0.1:")) {
            Process process = http(address, "other.json");
            assertEquals(1, process.waitFor());
            assertTrue(process.errorReader().readLine().startsWith("error: '" + address + "' is not a port"));
        }
    }
}
