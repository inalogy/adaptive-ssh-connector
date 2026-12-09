package com.inalogy.midpoint.connectors.ssh.integration;

import com.inalogy.midpoint.connectors.ssh.AdaptiveSshConfiguration;
import com.inalogy.midpoint.connectors.ssh.AdaptiveSshConnector;
import com.inalogy.midpoint.connectors.ssh.cmd.SessionManager;
import com.inalogy.midpoint.connectors.ssh.filter.SshFilter;
import com.inalogy.midpoint.connectors.ssh.utils.dynamicconfig.DynamicConfiguration;
import com.inalogy.midpoint.connectors.ssh.utils.dynamicconfig.DynamicConfigurationTestBuilder;
import org.identityconnectors.common.security.GuardedString;
import org.identityconnectors.framework.common.exceptions.ConnectorException;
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
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;

/**
 * Command lines for shellType powershell: a terminating error, break, continue or a parse error ends
 * the command at once instead of after the timeout, the scripts' own error handling is unchanged, and
 * the input lines Windows PowerShell echoes over OpenSSH are not taken as output.
 */
@Test(groups = "integration", singleThreaded = true)
public class PowerShellCommandLinesIntegrationTest {

    private static final String FATAL_ERROR_MARKER = "__FATAL_ERROR__";

    private EmbeddedSshServer pwshServer;
    private Path scriptDir;

    @BeforeMethod
    public void resetDynConfig() {
        DynamicConfigurationTestBuilder.reset();
    }

    @AfterMethod
    public void tearDown() {
        DynamicConfigurationTestBuilder.reset();
    }

    private static boolean isPwshInstalled() {
        for (String dir : System.getenv().getOrDefault("PATH", "").split(File.pathSeparator)) {
            if (new File(dir, "pwsh").canExecute() || new File(dir, "pwsh.exe").canExecute()) {
                return true;
            }
        }
        return false;
    }

    @BeforeClass
    public void startPwshServer() throws IOException {
        if (!isPwshInstalled()) {
            return;
        }
        scriptDir = Files.createTempDirectory("pwsh-scripts");
        pwshServer = new EmbeddedSshServer();
        pwshServer.startWithShellProcess("pwsh", "-NoProfile", "-NoLogo", "-NonInteractive", "-Command", "-");
    }

    @AfterClass
    public void stopPwshServer() throws IOException {
        if (pwshServer != null) {
            pwshServer.stop();
        }
    }

    private String script(String name, String content) throws IOException {
        Path file = scriptDir.resolve(name);
        Files.write(file, content.getBytes(StandardCharsets.UTF_8));
        return "& '" + file.toAbsolutePath() + "'";
    }

    private SessionManager pwshSession(String preloadContent, String fatalErrorMessage) throws IOException {
        if (pwshServer == null) {
            throw new SkipException("pwsh is not installed");
        }
        DynamicConfiguration dc = DynamicConfigurationTestBuilder.buildMinimal("|", "\n", "__NULL_VALUE__", " ");
        dc.getSettings().getSearchOperationSettings().setGeneralFatalErrorMessage(fatalErrorMessage);
        if (preloadContent != null) {
            Path preload = scriptDir.resolve("preload.ps1");
            Files.write(preload, preloadContent.getBytes(StandardCharsets.UTF_8));
            DynamicConfigurationTestBuilder.setPreloadScript(dc, preload.toAbsolutePath().toString(), "BASE-OK");
        }
        AdaptiveSshConfiguration cfg = new AdaptiveSshConfiguration();
        cfg.setHost("localhost");
        cfg.setPort(pwshServer.getPort());
        cfg.setUsername(EmbeddedSshServer.TEST_USER);
        cfg.setPassword(new GuardedString(EmbeddedSshServer.TEST_PASS.toCharArray()));
        cfg.setShellType("powershell");
        cfg.setArgumentStyle("dash");
        cfg.setUsePersistentShell(true);
        cfg.setConnectTimeout(5);
        cfg.setSshResponseTimeout(15);
        cfg.setKnownHosts(new String[]{pwshServer.getKnownHostsEntry()});
        SessionManager sessionManager = new SessionManager(cfg, dc);
        sessionManager.initSshClient();
        return sessionManager;
    }

    private SessionManager pwshSession(String preloadContent) throws IOException {
        return pwshSession(preloadContent, FATAL_ERROR_MARKER);
    }

    private void assertFailsAtOnce(SessionManager sessionManager, String command) {
        long start = System.nanoTime();
        ConnectorException thrown = Assert.expectThrows(ConnectorException.class, () -> sessionManager.exec(command));
        long seconds = (System.nanoTime() - start) / 1_000_000_000L;
        Assert.assertTrue(thrown.getMessage().contains(FATAL_ERROR_MARKER), thrown.getMessage());
        Assert.assertTrue(seconds < 10, "took " + seconds + " s: " + thrown.getMessage());
    }

    @Test
    public void testPowerShell_throwingScript_failsAtOnce() throws IOException {
        SessionManager sessionManager = pwshSession(null);
        try {
            assertFailsAtOnce(sessionManager, script("throw.ps1", "'partial'\nthrow 'boom'\n"));
        } finally {
            sessionManager.disposeSshClient();
        }
    }

    @Test
    public void testPowerShell_breakOutsideALoop_failsAtOnce() throws IOException {
        SessionManager sessionManager = pwshSession(null);
        try {
            assertFailsAtOnce(sessionManager, script("break.ps1", "'before'\nbreak\n'after'\n"));
        } finally {
            sessionManager.disposeSshClient();
        }
    }

    @Test
    public void testPowerShell_bindingErrorWithStop_failsAtOnce() throws IOException {
        SessionManager sessionManager = pwshSession("$ErrorActionPreference = 'Stop'\n'BASE-OK'\n");
        try {
            String command = script("bind.ps1", "param([ValidateSet('A','B')][string]$Loc)\n\"ran $Loc\"\n");
            assertFailsAtOnce(sessionManager, command + " -Loc 'Z'");
        } finally {
            sessionManager.disposeSshClient();
        }
    }

    @Test
    public void testPowerShell_parseErrorInTheCommand_failsAtOnce() throws IOException {
        SessionManager sessionManager = pwshSession(null);
        try {
            assertFailsAtOnce(sessionManager, script("ok.ps1", "'ok'\n") + " )");
        } finally {
            sessionManager.disposeSshClient();
        }
    }

    @Test
    public void testPowerShell_throwingScriptWithoutAFatalErrorMessage_fails() throws IOException {
        SessionManager sessionManager = pwshSession(null, "");
        try {
            String command = script("throw-no-marker.ps1", "throw 'boom'\n");
            ConnectorException thrown = Assert.expectThrows(ConnectorException.class, () -> sessionManager.exec(command));
            Assert.assertTrue(thrown.getMessage().contains("stopped before its end"), thrown.getMessage());
        } finally {
            sessionManager.disposeSshClient();
        }
    }

    @Test
    public void testPowerShell_statementTerminatingError_scriptRunsOn() throws IOException {
        SessionManager sessionManager = pwshSession(null);
        try {
            String output = sessionManager.exec(script("parse.ps1", "'before'\n[int]::Parse('x')\n'after'\n"));
            Assert.assertTrue(output.contains("before") && output.contains("after"), output);
            Assert.assertFalse(output.contains(FATAL_ERROR_MARKER), output);
        } finally {
            sessionManager.disposeSshClient();
        }
    }

    @Test
    public void testPowerShell_preloadedFunction_staysVisible() throws IOException {
        SessionManager sessionManager = pwshSession("function Get-Preloaded { 'preloaded' }\n'BASE-OK'\n");
        try {
            Assert.assertEquals(sessionManager.exec("Get-Preloaded"), "preloaded");
            Assert.assertEquals(sessionManager.exec("echo \"Hello\""), "Hello");
        } finally {
            sessionManager.disposeSshClient();
        }
    }

    // ---- a shell that echoes its input like Windows PowerShell over OpenSSH ----

    private AdaptiveSshConfiguration echoingConfig(EmbeddedSshServer server, String dynamicConfigFile) {
        AdaptiveSshConfiguration cfg = new AdaptiveSshConfiguration();
        cfg.setHost("localhost");
        cfg.setPort(server.getPort());
        cfg.setUsername(EmbeddedSshServer.TEST_USER);
        cfg.setPassword(new GuardedString(EmbeddedSshServer.TEST_PASS.toCharArray()));
        cfg.setShellType("powershell");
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

    @Test
    public void testEchoingPowerShell_echoedInputIsNoOutput() throws IOException {
        EmbeddedSshServer echoingServer = new EmbeddedSshServer();
        echoingServer.startAsEchoingPowerShell();
        echoingServer.registerCommandHandler("preload.ps1", cmd -> "BASE-OK");
        echoingServer.registerCommandHandler("searchScript", cmd ->
                "ExchangeGuid||UserPrincipalName||email\nguid-1||user1@test.com||user1@mail.com");
        echoingServer.registerCommandHandler("updateScript", cmd -> "");
        AdaptiveSshConnector connector = new AdaptiveSshConnector();
        connector.init(echoingConfig(echoingServer, "dynconfig-persistent-preload.json"));
        try {
            SshFilter filter = new SshFilter();
            filter.byUid = "guid-1";
            List<ConnectorObject> found = new ArrayList<>();
            connector.executeQuery(new ObjectClass("user"), filter, found::add, new OperationOptionsBuilder().build());
            Assert.assertEquals(found.size(), 1);
            Assert.assertEquals(found.get(0).getUid().getUidValue(), "guid-1");
            Set<AttributeDelta> mods = new HashSet<>();
            mods.add(AttributeDeltaBuilder.build("email", "updated@mail.com"));
            connector.updateDelta(new ObjectClass("user"), new Uid("guid-1"), mods, new OperationOptionsBuilder().build());
        } finally {
            connector.dispose();
            echoingServer.stop();
        }
    }

    @Test
    public void testEchoingPowerShell_outputWithoutALineEndIsKept() throws IOException {
        EmbeddedSshServer echoingServer = new EmbeddedSshServer();
        echoingServer.startAsEchoingPowerShell();
        echoingServer.registerCommandHandler("echo", cmd -> EmbeddedSshServer.WITHOUT_LINE_END + "Hello");
        AdaptiveSshConnector connector = new AdaptiveSshConnector();
        connector.init(echoingConfig(echoingServer, "dynconfig-exchange-basic.json"));
        try {
            connector.test();
        } finally {
            connector.dispose();
            echoingServer.stop();
        }
    }
}
