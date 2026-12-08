package com.inalogy.midpoint.connectors.ssh.integration;

import com.inalogy.midpoint.connectors.ssh.AdaptiveSshConfiguration;
import com.inalogy.midpoint.connectors.ssh.AdaptiveSshConnector;
import com.inalogy.midpoint.connectors.ssh.cmd.SessionManager;
import com.inalogy.midpoint.connectors.ssh.filter.SshFilter;
import com.inalogy.midpoint.connectors.ssh.utils.dynamicconfig.DynamicConfiguration;
import com.inalogy.midpoint.connectors.ssh.utils.dynamicconfig.DynamicConfigurationTestBuilder;
import org.identityconnectors.common.security.GuardedString;
import org.identityconnectors.framework.common.exceptions.ConnectionFailedException;
import org.identityconnectors.framework.common.exceptions.ConnectorIOException;
import org.identityconnectors.framework.common.objects.AttributeDelta;
import org.identityconnectors.framework.common.objects.AttributeDeltaBuilder;
import org.identityconnectors.framework.common.objects.ConnectorObject;
import org.identityconnectors.framework.common.objects.ObjectClass;
import org.identityconnectors.framework.common.objects.OperationOptionsBuilder;
import org.identityconnectors.framework.common.objects.Uid;
import org.testng.Assert;
import org.testng.SkipException;
import org.testng.annotations.AfterClass;
import org.testng.annotations.AfterMethod;
import org.testng.annotations.BeforeClass;
import org.testng.annotations.BeforeMethod;
import org.testng.annotations.Test;

import java.io.File;
import java.io.IOException;
import java.io.OutputStream;
import java.lang.reflect.Field;
import java.nio.file.Paths;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.function.BooleanSupplier;

/**
 * The persistent shell when things go wrong: a shell that ends early, a dead shell or connection,
 * a refused shell, dispose, and a lot of error output.
 */
@Test(groups = "integration", singleThreaded = true)
public class PersistentShellReliabilityIntegrationTest {

    private static final String SEARCH_RESPONSE =
            "ExchangeGuid||UserPrincipalName||email\nguid-1||user1@test.com||user1@mail.com";

    private static EmbeddedSshServer server;

    @BeforeClass
    public void startServer() throws IOException {
        server = new EmbeddedSshServer();
        server.start();
    }

    @AfterClass
    public void stopServer() throws IOException {
        server.stop();
    }

    @BeforeMethod
    public void resetHandlers() {
        server.clearHandlers();
        DynamicConfigurationTestBuilder.reset();
    }

    @AfterMethod
    public void tearDown() {
        DynamicConfigurationTestBuilder.reset();
    }

    private AdaptiveSshConfiguration config(String dynamicConfigFile) {
        AdaptiveSshConfiguration cfg = new AdaptiveSshConfiguration();
        cfg.setHost("localhost");
        cfg.setPort(server.getPort());
        cfg.setUsername(EmbeddedSshServer.TEST_USER);
        cfg.setPassword(new GuardedString(EmbeddedSshServer.TEST_PASS.toCharArray()));
        cfg.setShellType("shell");
        cfg.setArgumentStyle("dash");
        cfg.setUsePersistentShell(true);
        cfg.setSchemaFilePath(Paths.get("src/test/resources/unit/schema-basic.json").toAbsolutePath().toString());
        cfg.setDynamicConfigurationFilePath(
                Paths.get("src/test/resources/unit/" + dynamicConfigFile).toAbsolutePath().toString());
        cfg.setConnectTimeout(5);
        cfg.setSshResponseTimeout(5);
        cfg.setKnownHosts(new String[]{server.getKnownHostsEntry()});
        return cfg;
    }

    private AdaptiveSshConnector connector(AdaptiveSshConfiguration cfg) {
        AdaptiveSshConnector connector = new AdaptiveSshConnector();
        connector.init(cfg);
        return connector;
    }

    private AdaptiveSshConnector connector() {
        return connector(config("dynconfig-exchange-basic.json"));
    }

    private void update(AdaptiveSshConnector connector) {
        Set<AttributeDelta> mods = new HashSet<>();
        mods.add(AttributeDeltaBuilder.build("email", "updated@mail.com"));
        connector.updateDelta(new ObjectClass("user"), new Uid("guid-1"), mods, new OperationOptionsBuilder().build());
    }

    private static boolean waitFor(BooleanSupplier condition) throws InterruptedException {
        for (int i = 0; i < 50; i++) {
            if (condition.getAsBoolean()) {
                return true;
            }
            Thread.sleep(100);
        }
        return condition.getAsBoolean();
    }

    private static boolean isAlive(AdaptiveSshConnector connector) {
        try {
            connector.checkAlive();
            return true;
        } catch (ConnectionFailedException e) {
            return false;
        }
    }

    @Test
    public void testUpdate_shellEndsBeforeTheEndMarker_fails() {
        server.registerCommandHandler("updateScript", cmd -> EmbeddedSshServer.CLOSE_SHELL_RESPONSE);
        AdaptiveSshConnector connector = connector();
        try {
            ConnectorIOException thrown = Assert.expectThrows(ConnectorIOException.class, () -> update(connector));
            Assert.assertTrue(thrown.getMessage().contains("end marker"), thrown.getMessage());
            Assert.assertFalse(thrown.getMessage().contains("timed out"), thrown.getMessage());
        } finally {
            connector.dispose();
        }
    }

    @Test
    public void testUpdate_noAnswer_timesOut() {
        server.registerCommandHandler("updateScript", cmd -> {
            try {
                Thread.sleep(3000);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
            }
            return "";
        });
        AdaptiveSshConfiguration cfg = config("dynconfig-exchange-basic.json");
        cfg.setSshResponseTimeout(1);
        AdaptiveSshConnector connector = connector(cfg);
        try {
            ConnectorIOException thrown = Assert.expectThrows(ConnectorIOException.class, () -> update(connector));
            Assert.assertTrue(thrown.getMessage().contains("timed out"), thrown.getMessage());
        } finally {
            connector.dispose();
        }
    }

    @Test
    public void testShellWriteFails_reportedAsAConnectionError() throws Exception {
        server.registerCommandHandler("echo", cmd -> "Hello");
        AdaptiveSshConnector connector = connector();
        try {
            connector.test();
            Field managerField = AdaptiveSshConnector.class.getDeclaredField("sshManager");
            managerField.setAccessible(true);
            Field writerField = SessionManager.class.getDeclaredField("shellWriter");
            writerField.setAccessible(true);
            writerField.set(managerField.get(connector), new OutputStream() {
                @Override
                public void write(int b) throws IOException {
                    throw new IOException("Broken pipe (test)");
                }
            });
            ConnectorIOException thrown = Assert.expectThrows(ConnectorIOException.class, connector::test);
            Assert.assertTrue(thrown.getMessage().contains("Broken pipe (test)"), thrown.getMessage());
            Assert.assertFalse(thrown.getMessage().contains("timed out"), thrown.getMessage());
        } finally {
            connector.dispose();
        }
    }

    @Test
    public void testCheckAlive_beforeTheFirstOperation_alive() {
        AdaptiveSshConnector connector = connector();
        try {
            connector.checkAlive();
        } finally {
            connector.dispose();
        }
    }

    @Test
    public void testCheckAlive_shellClosedByTheServer_fails() throws Exception {
        server.registerCommandHandler("echo", cmd -> "Hello");
        AdaptiveSshConnector connector = connector();
        try {
            connector.test();
            server.closeOpenShells();
            Assert.assertTrue(waitFor(() -> !isAlive(connector)), "checkAlive passes with a dead shell");
        } finally {
            connector.dispose();
        }
    }

    @Test
    public void testShellRefusedOnce_nextOperationWorks() {
        server.registerCommandHandler("echo", cmd -> "Hello");
        server.refuseNextShell();
        AdaptiveSshConnector connector = connector();
        try {
            Assert.expectThrows(ConnectionFailedException.class, connector::test);
            connector.test();
        } finally {
            connector.dispose();
        }
    }

    @Test
    public void testConnectionDropped_nextOperationReconnects() throws Exception {
        server.registerCommandHandler("echo", cmd -> "Hello");
        AdaptiveSshConnector connector = connector();
        try {
            connector.test();
            server.dropConnections();
            Assert.assertTrue(waitFor(() -> !isAlive(connector)), "the dropped connection is not noticed");
            connector.test();
        } finally {
            connector.dispose();
        }
    }

    @Test
    public void testDispose_withoutAnOperation_runsNoScript() {
        int[] preloads = {0};
        int[] disposals = {0};
        server.registerCommandHandler("preload.ps1", cmd -> {
            preloads[0]++;
            return "BASE-OK";
        });
        server.registerCommandHandler("dispose.ps1", cmd -> {
            disposals[0]++;
            return "";
        });
        AdaptiveSshConnector connector = connector(config("dynconfig-persistent-preload.json"));
        connector.dispose();
        Assert.assertEquals(preloads[0], 0, "dispose started a shell and ran the preload script");
        Assert.assertEquals(disposals[0], 0, "dispose ran the dispose script without a shell");
    }

    @Test
    public void testDispose_failingDisposeScript_stillDisconnects() throws Exception {
        server.registerCommandHandler("preload.ps1", cmd -> "BASE-OK");
        server.registerCommandHandler("searchScript", cmd -> SEARCH_RESPONSE);
        server.registerCommandHandler("dispose.ps1", cmd -> "__FATAL_ERROR__");
        AdaptiveSshConnector connector = connector(config("dynconfig-persistent-preload.json"));
        SshFilter filter = new SshFilter();
        filter.byUid = "guid-1";
        List<ConnectorObject> found = new ArrayList<>();
        connector.executeQuery(new ObjectClass("user"), filter, found::add, new OperationOptionsBuilder().build());
        connector.dispose();
        Assert.assertTrue(waitFor(() -> server.getActiveSessionCount() == 0), "the SSH connection stays open");
    }

    // ---- a real PowerShell as the shell, where pwsh is installed ----

    private static boolean isPwshInstalled() {
        for (String dir : System.getenv().getOrDefault("PATH", "").split(File.pathSeparator)) {
            if (new File(dir, "pwsh").canExecute() || new File(dir, "pwsh.exe").canExecute()) {
                return true;
            }
        }
        return false;
    }

    @Test
    public void testPowerShell_muchErrorOutput_shellStaysUsable() throws IOException {
        if (!isPwshInstalled()) {
            throw new SkipException("pwsh is not installed");
        }
        EmbeddedSshServer pwshServer = new EmbeddedSshServer();
        pwshServer.startWithShellProcess("pwsh", "-NoProfile", "-NoLogo", "-NonInteractive", "-Command", "-");
        DynamicConfiguration dc = DynamicConfigurationTestBuilder.buildMinimal("|", "\n", "__NULL_VALUE__", " ");
        AdaptiveSshConfiguration cfg = config("dynconfig-exchange-basic.json");
        cfg.setPort(pwshServer.getPort());
        cfg.setKnownHosts(new String[]{pwshServer.getKnownHostsEntry()});
        cfg.setShellType("powershell");
        cfg.setSshResponseTimeout(15);
        SessionManager sessionManager = new SessionManager(cfg, dc);
        sessionManager.initSshClient();
        try {
            String errorOutput3Mb = "1..3000 | ForEach-Object { [Console]::Error.WriteLine('e' * 1023) }";
            Assert.assertEquals(sessionManager.exec(errorOutput3Mb + " ; 'written'"), "written");
            Assert.assertEquals(sessionManager.exec("echo \"Hello\""), "Hello");
        } finally {
            sessionManager.disposeSshClient();
            pwshServer.stop();
        }
    }
}
