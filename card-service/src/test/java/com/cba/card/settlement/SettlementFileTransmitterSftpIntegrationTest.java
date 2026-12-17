package com.cba.card.settlement;

import com.jcraft.jsch.ChannelSftp;
import com.jcraft.jsch.JSch;
import com.jcraft.jsch.KeyPair;
import com.jcraft.jsch.Session;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.web.client.RestTemplate;
import org.testcontainers.containers.GenericContainer;
import org.testcontainers.containers.wait.strategy.Wait;
import org.testcontainers.images.builder.Transferable;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;
import org.testcontainers.utility.DockerImageName;

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.util.Properties;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/**
 * End-to-end integration test for {@link SettlementFileTransmitter}'s SFTP path against a
 * real OpenSSH server ({@code linuxserver/openssh-server}) using genuine public-key
 * authentication — the exact mechanism the Visa/Mastercard/Verve/UnionPay settlement
 * transmitters use in production.
 *
 * <p><b>Image:</b> multi-arch (amd64 + arm64), so the test runs natively on CI and on Apple
 * Silicon. It was {@code atmoz/sftp}, which is amd64-only: emulated on an arm64 Mac, sshd
 * can't install its seccomp sandbox ({@code prctl(PR_SET_SECCOMP): Invalid argument}) and
 * closes every connection, so the test failed on every developer Mac while passing in CI.
 *
 * <p>Exercises the real JSch stack: {@code addIdentity} with a runtime-generated RSA key,
 * session connect, {@code cd} into the remote drop directory, and a binary {@code put}.
 * The uploaded file is then downloaded over a second SFTP session and byte-compared —
 * proving the transmission actually landed, not merely that {@code transmit()} returned.
 *
 * <p><b>SSH library note:</b> card-service uses the maintained {@code com.github.mwiede:jsch}
 * fork (same {@code com.jcraft.jsch} package as the original, unmaintained
 * {@code com.jcraft:jsch:0.1.55}). The fork ships modern KEX/host-key/cipher algorithms, so
 * it negotiates with the container's default modern OpenSSH out of the box — no legacy-algo
 * server tweak is needed. (The original 0.1.55 failed here with "Algorithm negotiation fail".)
 */
@Testcontainers
@DisplayName("SettlementFileTransmitter (SFTP) — end-to-end against an OpenSSH container")
class SettlementFileTransmitterSftpIntegrationTest {

    private static final String USER = "cba";
    private static final String REMOTE_DIR = "upload";

    /** Home directory of {@link #USER} in the image; the remote drop directory is created under it. */
    private static final String HOME = "/config";
    private static final int SSH_PORT = 2222;

    /**
     * Runs as root during the image's init, after the user exists and before sshd accepts logins
     * ({@code [ls.io-init] done.} is logged after it): the transmitter {@code cd}s into an existing
     * drop directory, as at a scheme.
     */
    private static final String CREATE_DROP_DIR =
            "#!/bin/sh\nmkdir -p " + HOME + "/" + REMOTE_DIR + " && chown " + USER + " " + HOME + "/" + REMOTE_DIR + "\n";

    // Generate the key pair BEFORE the container is defined — the public key is passed in
    // so the image writes it to the user's authorized_keys during startup.
    private static final String PRIVATE_KEY_PATH;
    private static final byte[] PUBLIC_KEY;
    static {
        try {
            JSch jsch = new JSch();
            KeyPair kp = KeyPair.genKeyPair(jsch, KeyPair.RSA, 2048);
            File priv = File.createTempFile("sftp_itest_", ".pem");
            priv.deleteOnExit();
            kp.writePrivateKey(priv.getAbsolutePath());
            ByteArrayOutputStream pub = new ByteArrayOutputStream();
            kp.writePublicKey(pub, "cba-itest");
            kp.dispose();
            PRIVATE_KEY_PATH = priv.getAbsolutePath();
            PUBLIC_KEY = pub.toByteArray();
        } catch (Exception e) {
            throw new ExceptionInInitializerError(e);
        }
    }

    @Container
    @SuppressWarnings("resource") // Testcontainers manages the @Container lifecycle
    static final GenericContainer<?> SFTP =
            new GenericContainer<>(DockerImageName.parse("linuxserver/openssh-server:10.3_p1-r2-ls247"))
                    .withEnv("USER_NAME", USER)
                    .withEnv("PUBLIC_KEY", new String(PUBLIC_KEY, StandardCharsets.UTF_8).trim())
                    .withEnv("PUID", "1000")
                    .withEnv("PGID", "1000")        // no PASSWORD_ACCESS: key authentication only
                    .withCopyToContainer(Transferable.of(CREATE_DROP_DIR.getBytes(StandardCharsets.UTF_8), 0755),
                            "/custom-cont-init.d/10-drop-dir")
                    .withExposedPorts(SSH_PORT)
                    .waitingFor(Wait.forLogMessage(".*\\[ls\\.io-init\\] done\\..*", 1));

    /**
     * The container's genuine host keys, rendered as known_hosts entries for the mapped port.
     * All key types are included so whichever algorithm JSch negotiates has a pinned match.
     */
    private static String containerHostKeys() throws Exception {
        var res = SFTP.execInContainer("sh", "-c", "cat " + HOME + "/ssh_host_keys/ssh_host_*_key.pub");
        StringBuilder sb = new StringBuilder();
        for (String line : res.getStdout().split("\n")) {
            String trimmed = line.trim();
            if (trimmed.isEmpty()) continue;
            String[] parts = trimmed.split("\\s+");   // "keytype base64 comment"
            sb.append("[").append(SFTP.getHost()).append("]:").append(SFTP.getMappedPort(SSH_PORT))
              .append(" ").append(parts[0]).append(" ").append(parts[1]).append("\n");
        }
        return sb.toString();
    }

    /** Base config with the container's real host key pinned via the inline-entry mechanism. */
    private SettlementExportProperties propsForVisa() throws Exception {
        SettlementExportProperties.SchemeExportConfig cfg = new SettlementExportProperties.SchemeExportConfig();
        cfg.setEnabled(true);
        cfg.setSftpHost(SFTP.getHost());
        cfg.setSftpPort(SFTP.getMappedPort(SSH_PORT));
        cfg.setSftpUser(USER);
        cfg.setSftpKeyPath(PRIVATE_KEY_PATH);
        cfg.setRemoteDir(REMOTE_DIR);
        cfg.setSftpKnownHostsEntry(containerHostKeys());

        SettlementExportProperties props = new SettlementExportProperties();
        props.getSchemes().put("visa", cfg);
        return props;
    }

    /**
     * Writes a known_hosts file pinning {@code host:port} to the supplied public key blob.
     * Non-standard ports use the bracketed OpenSSH form: {@code [host]:port keytype base64}.
     */
    private static String writeKnownHosts(String keyTypeAndBlob) throws Exception {
        File kh = File.createTempFile("known_hosts_", "");
        kh.deleteOnExit();
        String line = "[" + SFTP.getHost() + "]:" + SFTP.getMappedPort(SSH_PORT) + " " + keyTypeAndBlob + "\n";
        java.nio.file.Files.writeString(kh.toPath(), line);
        return kh.getAbsolutePath();
    }

    /** A syntactically valid RSA host key that is NOT the container's — an impostor. */
    private static String impostorHostKey() throws Exception {
        JSch jsch = new JSch();
        KeyPair kp = KeyPair.genKeyPair(jsch, KeyPair.RSA, 2048);
        ByteArrayOutputStream pub = new ByteArrayOutputStream();
        kp.writePublicKey(pub, "impostor");
        kp.dispose();
        // writePublicKey emits OpenSSH "ssh-rsa AAAA... comment"; keep type + blob only.
        String[] parts = pub.toString(StandardCharsets.UTF_8).trim().split("\\s+");
        return parts[0] + " " + parts[1];
    }

    @Test
    @DisplayName("transmit() fails closed with an actionable message when no host key is pinned at all")
    void failsClosedWhenHostKeyNotPinned() throws Exception {
        SettlementExportProperties props = propsForVisa();
        props.forScheme("visa").setSftpKnownHostsEntry(null);
        props.forScheme("visa").setSftpKnownHostsPath(null);

        SettlementFileTransmitter transmitter =
                new SettlementFileTransmitter(props, new RestTemplate());

        assertThatThrownBy(() -> transmitter.transmit(
                    "payload".getBytes(StandardCharsets.UTF_8), "unpinned.dat", "visa", "SFTP"))
                .isInstanceOf(SettlementTransmissionException.class)
                // Operators must be told which properties to set, not handed JSch's
                // opaque "UnknownHostKey". The check must also happen BEFORE connecting,
                // so no authentication attempt is ever made to an unverified host.
                .hasMessageContaining("host key")
                .hasMessageContaining("sftp-known-hosts");
    }

    @Test
    @DisplayName("transmit() REFUSES to upload when the server's host key does not match the pinned key (MITM)")
    void refusesMismatchedHostKey() throws Exception {
        SettlementExportProperties props = propsForVisa();
        // Replace the genuine pinned key with an impostor's, via the file-path mechanism.
        props.forScheme("visa").setSftpKnownHostsEntry(null);
        props.forScheme("visa").setSftpKnownHostsPath(writeKnownHosts(impostorHostKey()));

        SettlementFileTransmitter transmitter =
                new SettlementFileTransmitter(props, new RestTemplate());

        assertThatThrownBy(() -> transmitter.transmit(
                    "payload".getBytes(StandardCharsets.UTF_8), "mitm.dat", "visa", "SFTP"))
                .isInstanceOf(SettlementTransmissionException.class);

        // And prove it did not land on the server despite the failure.
        assertThatThrownBy(() -> downloadViaSftp("mitm.dat"))
                .as("file must not exist on the server after a refused transmission")
                .isInstanceOf(Exception.class);
    }

    @Test
    @DisplayName("transmit() uploads a settlement file over SFTP; it is retrievable and byte-identical")
    void transmitsOverSftp() throws Exception {
        SettlementFileTransmitter transmitter =
                new SettlementFileTransmitter(propsForVisa(), new RestTemplate());

        byte[] fileBytes = "H|VISA|BASE2|SETTLEMENT|20260703\nD|4111********1111|100.00|USD\nT|1|100.00\n"
                .getBytes(StandardCharsets.UTF_8);
        String fileName = "cba_visa_settlement_20260703.dat";

        transmitter.transmit(fileBytes, fileName, "visa", "SFTP");

        byte[] downloaded = downloadViaSftp(fileName);
        assertThat(downloaded).isEqualTo(fileBytes);
    }

    /** Independently pull the uploaded file back down to prove it actually landed. */
    private byte[] downloadViaSftp(String fileName) throws Exception {
        JSch jsch = new JSch();
        jsch.addIdentity(PRIVATE_KEY_PATH);
        Session session = jsch.getSession(USER, SFTP.getHost(), SFTP.getMappedPort(SSH_PORT));
        Properties cfg = new Properties();
        cfg.put("StrictHostKeyChecking", "no");
        session.setConfig(cfg);
        session.connect(15_000);

        ChannelSftp channel = (ChannelSftp) session.openChannel("sftp");
        channel.connect(10_000);
        try {
            channel.cd(REMOTE_DIR);
            try (InputStream in = channel.get(fileName)) {
                return in.readAllBytes();
            }
        } finally {
            channel.disconnect();
            session.disconnect();
        }
    }
}
