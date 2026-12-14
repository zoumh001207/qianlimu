package cn.qianlimu.account;

import java.io.IOException;
import java.net.InetAddress;
import java.net.ServerSocket;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.KeyStore;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.TimeUnit;

/** 证书仅对本次联测的回环地址有效，信任库只供限定的测试进程使用。 */
record TestTls(Path directory, String password) {
    static Path binary(String name) {
        String ext = System.getProperty("os.name").startsWith("Windows") ? ".exe" : "";
        return Path.of(System.getProperty("java.home"), "bin", name + ext);
    }

    static TestTls create(Path directory) throws Exception {
        return create(directory, "IP:127.0.0.1,DNS:localhost");
    }

    static TestTls dnsOnly(Path directory) throws Exception {
        return create(directory, "DNS:localhost");
    }

    private static TestTls create(Path directory, String names) throws Exception {
        Files.createDirectories(directory);
        TestTls tls = new TestTls(directory, UUID.randomUUID().toString());
        var parameters = List.of(binary("keytool").toString(), "-genkeypair", "-alias", "loopback",
                "-keyalg", "EC", "-groupname", "secp256r1", "-validity", "2", "-dname", "CN=localhost",
                "-ext", "SAN=" + names, "-storetype", "PKCS12", "-keystore",
                tls.server().toString(), "-storepass:env", "QLM_TEST_CERT_PASS", "-noprompt");
        ProcessBuilder builder = new ProcessBuilder(parameters).redirectErrorStream(true);
        builder.environment().put("QLM_TEST_CERT_PASS", tls.password);
        var proc = builder.start();
        try {
            if (!proc.waitFor(20, TimeUnit.SECONDS) || proc.exitValue() != 0) {
                throw new IOException("无法生成临时回环证书");
            }
        } finally {
            if (proc.isAlive()) proc.destroyForcibly();
        }
        var trust = KeyStore.getInstance("PKCS12");
        trust.load(null, null);
        trust.setCertificateEntry("loopback", tls.keys().getCertificate("loopback"));
        try (var output = Files.newOutputStream(tls.trust())) {
            trust.store(output, tls.password.toCharArray());
        }
        return tls;
    }

    KeyStore keys() throws Exception {
        return KeyStore.getInstance(server().toFile(), password.toCharArray());
    }

    Path server() { return directory.resolve("server.p12"); }
    Path trust() { return directory.resolve("trust.p12"); }

    static int port() throws IOException {
        try (var socket = new ServerSocket(0, 1, InetAddress.getByName("127.0.0.1"))) {
            return socket.getLocalPort();
        }
    }

    List<String> javaArgs(boolean trusted) {
        List<String> args = new ArrayList<>(List.of(binary("java").toString(), "-Dfile.encoding=UTF-8",
                "-XX:ActiveProcessorCount=2", "-Djava.net.useSystemProxies=false"));
        if (trusted) {
            args.add("-Djavax.net.ssl.trustStore=" + trust());
            args.add("-Djavax.net.ssl.trustStorePassword=" + password);
            args.add("-Djavax.net.ssl.trustStoreType=PKCS12");
        }
        return args;
    }

    @Override public String toString() { return "TestTls[临时证书]"; }
}
