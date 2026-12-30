package com.nexabank.e2e;

import java.io.IOException;
import java.net.*;
import java.net.http.*;
import java.nio.file.*;
import java.sql.*;
import java.time.Duration;
import java.util.*;
import java.util.concurrent.TimeUnit;

final class BankStack implements AutoCloseable {
    private final String password = "Test!" + UUID.randomUUID();
    private final List<Process> processes = new ArrayList<>();
    private final Map<String, String> urls = new LinkedHashMap<>();
    private String container;
    private String broker;
    private Process notification;
    String bootstrap;
    private String jdbc;
    final TestIssuer auth = new TestIssuer();
    final HttpClient http = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(2)).build();

    BankStack() throws Exception {}

    String api() { return urls.get("api-gateway") + "/api/v1"; }
    String accounts() { return urls.get("account-service"); }

    private String docker(String... args) throws Exception {
        var command = new ArrayList<>(List.of("docker"));
        command.addAll(List.of(args));
        var builder = new ProcessBuilder(command).redirectError(ProcessBuilder.Redirect.INHERIT);
        builder.environment().put("MSSQL_SA_PASSWORD", password);
        var process = builder.start();
        if (!process.waitFor(60, TimeUnit.SECONDS)) {
            process.destroyForcibly();
            throw new IOException("Docker timed out");
        }
        if (process.exitValue() != 0) throw new IOException("Docker failed on " + args[0]);
        return new String(process.getInputStream().readAllBytes()).trim();
    }

    Connection connect(String database) throws SQLException {
        return DriverManager.getConnection(jdbc + ";databaseName=" + database, "sa", password);
    }

    void start() throws Exception {
        if (Boolean.getBoolean("withKafka")) {
            try (var socket = new ServerSocket(0, 1, InetAddress.getByName("127.0.0.1"))) {
                bootstrap = "127.0.0.1:" + socket.getLocalPort();
            }
            broker = docker("run", "--pull=never", "--rm", "-d", "-p", bootstrap + ":9092",
                    "-e", "KAFKA_NODE_ID=1", "-e", "KAFKA_PROCESS_ROLES=broker,controller",
                    "-e", "KAFKA_CONTROLLER_QUORUM_VOTERS=1@localhost:9093",
                    "-e", "KAFKA_CONTROLLER_LISTENER_NAMES=CONTROLLER",
                    "-e", "KAFKA_LISTENERS=PLAINTEXT://:9092,CONTROLLER://:9093",
                    "-e", "KAFKA_ADVERTISED_LISTENERS=PLAINTEXT://" + bootstrap,
                    "-e", "KAFKA_LISTENER_SECURITY_PROTOCOL_MAP=CONTROLLER:PLAINTEXT,PLAINTEXT:PLAINTEXT",
                    "-e", "KAFKA_AUTO_CREATE_TOPICS_ENABLE=false", "-e", "KAFKA_OFFSETS_TOPIC_REPLICATION_FACTOR=1",
                    "-e", "KAFKA_HEAP_OPTS=-Xms128m -Xmx384m", "apache/kafka:4.1.1");
        }
        container = docker("run", "--pull=never", "--rm", "-d", "-p", "127.0.0.1::1433",
                "-e", "ACCEPT_EULA=Y", "-e", "MSSQL_SA_PASSWORD", "-e", "MSSQL_PID=Developer",
                "mcr.microsoft.com/mssql/server:2022-latest");
        String address = docker("port", container, "1433/tcp");
        if (!address.matches("127[.]0[.]0[.]1:[0-9]+")) throw new IOException(address);
        jdbc = "jdbc:sqlserver://" + address + ";encrypt=true;trustServerCertificate=true;loginTimeout=3";
        long sqlDeadline = System.nanoTime() + Duration.ofMinutes(2).toNanos();
        while (true) {
            try (var connection = connect("master")) { break; }
            catch (SQLException e) {
                if (System.nanoTime() >= sqlDeadline) throw e;
                Thread.sleep(1000);
            }
        }
        var services = List.of("customer-service", "account-service", "transaction-service",
                "ledger-service", "notification-service", "api-gateway");
        try (var connection = connect("master"); var sql = connection.createStatement()) {
            for (String name : services) {
                if (name.endsWith("-service")) sql.execute("CREATE DATABASE " + database(name));
                String url;
                do {
                    try (var socket = new ServerSocket(0, 1, InetAddress.getByName("127.0.0.1"))) {
                        url = "http://127.0.0.1:" + socket.getLocalPort();
                    }
                } while (urls.containsValue(url));
                urls.put(name, url);
            }
        }
        for (String name : services) {
            var process = launch(name, name);
            if (name.equals("notification-service")) notification = process;
        }
        long deadline = System.nanoTime() + Duration.ofMinutes(3).toNanos();
        for (String url : urls.values()) {
            var health = HttpRequest.newBuilder(URI.create(url + "/actuator/health"))
                    .timeout(Duration.ofSeconds(3)).build();
            while (true) {
                if (System.nanoTime() > deadline || processes.stream().anyMatch(p -> !p.isAlive()))
                    throw new IOException("Startup failed. Check integration-tests/build/stack logs for " + urls);
                try {
                    if (http.send(health, HttpResponse.BodyHandlers.discarding()).statusCode() == 200) break;
                } catch (IOException starting) { /* still binding */ }
                Thread.sleep(500);
            }
        }
    }

    private static String database(String name) { return name.split("-")[0] + "_db"; }

    void stopNotification() throws Exception {
        notification.destroyForcibly();
        if (!notification.waitFor(10, TimeUnit.SECONDS)) throw new IOException("Notification did not stop");
    }

    void restartNotification() throws IOException {
        notification = launch("notification-service", "notification-service");
    }

    Process addLedger(int number) throws IOException {
        String instance = "ledger-service-" + number;
        return launch("ledger-service", instance);
    }

    private Process launch(String name, String instance) throws IOException {
        var dir = Files.createDirectories(Path.of("build", "stack"));
        int port;
        if (urls.containsKey(instance)) {
            port = URI.create(urls.get(instance)).getPort();
        } else {
            try (var socket = new ServerSocket(0, 1, InetAddress.getByName("127.0.0.1"))) {
                port = socket.getLocalPort();
            }
            urls.put(instance, "http://127.0.0.1:" + port);
        }
        var builder = new ProcessBuilder(Path.of(System.getProperty("java.home"), "bin", "java").toString(),
                "-Xmx192m", "-XX:ActiveProcessorCount=2", "-XX:TieredStopAtLevel=1", "-jar", System.getProperty(name),
                "--server.address=127.0.0.1", "--server.port=" + port,
                "--spring.config.location=classpath:/application.yml")
                .directory(dir.toFile()).redirectErrorStream(true).redirectOutput(dir.resolve(instance + ".log").toFile());
        var env = builder.environment();
        env.keySet().removeIf(k -> !Set.of("SYSTEMROOT","PATH","TEMP","TMP","WINDIR","HOME","USERPROFILE")
                .contains(k.toUpperCase(Locale.ROOT)));
        env.put("KEYCLOAK_ISSUER", auth.issuer);
        // Cold JVMs share a developer workstation during this suite.
        env.put("GATEWAY_CUSTOMER_TIMEOUT", "20s");
        env.put("GATEWAY_ACCOUNT_TIMEOUT", "20s");
        env.put("GATEWAY_URL", urls.get("api-gateway"));
        env.put("ACCOUNT_SERVICE_URL", accounts());
        env.put("CUSTOMER_SERVICE_URL", urls.get("customer-service"));
        env.put("TRANSACTION_SERVICE_URL", urls.get("transaction-service"));
        if (name.equals("transaction-service")) {
            env.put("TRANSACTION_CLIENT_SECRET", auth.secret);
        }
        if (bootstrap != null && Set.of("transaction-service", "ledger-service", "notification-service").contains(name)) {
            env.put("KAFKA_EVENTS_ENABLED", "true");
            env.put("KAFKA_BOOTSTRAP_SERVERS", bootstrap);
        }
        if (name.endsWith("-service")) {
            env.put("DB_URL", jdbc + ";databaseName=" + database(name));
            env.put("MSSQL_SA_PASSWORD", password);
        }
        var process = builder.start();
        processes.add(process);
        return process;
    }

    String ledgerClientPrefix(int number) {
        return "ledger-" + URI.create(urls.get("ledger-service-" + number)).getPort();
    }

    public void close() throws Exception {
        try {
            processes.forEach(Process::destroy);
            for (var p : processes) if (!p.waitFor(5, TimeUnit.SECONDS)) p.destroyForcibly();
        } finally {
            auth.close();
            http.shutdownNow();
            try {
                if (container != null) docker("rm", "-f", container);
            } finally {
                if (broker != null) docker("rm", "-f", broker);
            }
        }
    }
}
