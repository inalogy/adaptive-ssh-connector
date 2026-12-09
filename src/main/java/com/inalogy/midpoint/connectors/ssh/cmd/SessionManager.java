package com.inalogy.midpoint.connectors.ssh.cmd;

import java.io.*;
import java.nio.charset.StandardCharsets;
import java.util.Objects;
import java.util.UUID;
import java.util.concurrent.Callable;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import java.nio.charset.Charset;
import java.util.regex.Pattern;

import com.inalogy.midpoint.connectors.ssh.AdaptiveSshConfiguration;
import com.inalogy.midpoint.connectors.ssh.utils.dynamicconfig.DynamicConfiguration;
import com.inalogy.midpoint.connectors.ssh.utils.Constants;

import com.inalogy.midpoint.connectors.ssh.utils.dynamicconfig.FlagSettings;
import org.identityconnectors.common.logging.Log;
import org.identityconnectors.framework.common.exceptions.AlreadyExistsException;
import org.identityconnectors.framework.common.exceptions.ConnectionFailedException;
import org.identityconnectors.framework.common.exceptions.ConnectorException;
import org.identityconnectors.framework.common.exceptions.ConnectorIOException;

import net.schmizz.keepalive.KeepAliveProvider;
import net.schmizz.sshj.DefaultConfig;
import net.schmizz.sshj.SSHClient;
import net.schmizz.sshj.common.IOUtils;
import net.schmizz.sshj.connection.ConnectionException;
import net.schmizz.sshj.connection.channel.direct.Session;
import net.schmizz.sshj.transport.TransportException;
import net.schmizz.sshj.transport.verification.HostKeyVerifier;
import org.identityconnectors.framework.common.exceptions.UnknownUidException;

public class SessionManager {
    private Session.Shell shell = null;
    private BufferedReader shellReader = null;
    private OutputStream shellWriter = null;
    private final AdaptiveSshConfiguration configuration;
    private SSHClient ssh;
    private Session session = null;
    private final HostKeyVerifier hostKeyVerifier;
    private final AuthenticationManager authManager;
    private static final Log LOG = Log.getLog(SessionManager.class);
    private DynamicConfiguration dynamicConfiguration;
    // pwsh 7 writes cursor-key mode sequences each time it reads a line; they would precede output.
    private static final Pattern TERMINAL_CONTROL_SEQUENCE = Pattern.compile("\u001B\\[[0-9;?]*[A-Za-z]");
    private static final String COMMAND_STOPPED =
            "The command stopped before its end: a terminating error, or break or continue outside a loop.";

    public SessionManager(AdaptiveSshConfiguration configuration, DynamicConfiguration dynamicConfiguration) {
        this.configuration = configuration;
        this.hostKeyVerifier = new ConnectorKnownHostsVerifier().parse(this.configuration.getKnownHosts())
                .acceptAnyHostKey(this.configuration.isAcceptAnyHostKey());
        this.authManager = new AuthenticationManager(this.configuration);
        this.dynamicConfiguration = dynamicConfiguration;
    }

    public String exec(String processedCommand) {
        if (configuration.isUsePersistentShell()) {
            return execViaShell(processedCommand);
        } else {
            return execViaExec(processedCommand);
        }
    }

    private String execViaExec(String processedCommand) {
        startSession();
        Session.Command cmd = null;
        try {
            cmd = session.exec(processedCommand);

            LOG.ok("---- executing ssh command -----------");
            LOG.ok("processedCommand: {0} ", processedCommand);

            String output = IOUtils.readFully(cmd.getInputStream()).toString();
            LOG.ok("SSH command output: {0}", output);

            String error = IOUtils.readFully(cmd.getErrorStream()).toString();
            LOG.ok("SSH command error: {0}", error);
            LOG.ok("command exitErrorMsg: {0}", cmd.getExitErrorMessage());
            LOG.ok("command exitStatus: {0}", cmd.getExitStatus());
            LOG.ok("command exitSignal: {0}", cmd.getExitSignal());
            LOG.ok("--------------------------------------");

            if (!error.isEmpty()) {
                throw new ConnectorException("Error executing SSH command: " + error);
            }

            cmd.join(configuration.getSshResponseTimeout(), TimeUnit.SECONDS);
            LOG.ok("SSH command exit status: {0}", cmd.getExitStatus());

            handleErrors(output);
            return output;

        } catch (ConnectionException | TransportException e) {
            throw new ConnectorIOException("Network error: " + e.getMessage(), e);
        } catch (IOException e) {
            throw new ConnectorIOException("Error reading output: " + e.getMessage(), e);
        } finally {
            if (cmd != null) {
                try { cmd.close(); } catch (Exception ignored) {}
            }
            closeSession();
        }
    }

    private String execViaShell(String processedCommand) {
        startSession();
        try {
            String output = runShellWithMarkers(processedCommand, configuration.getSshResponseTimeout());
            handleErrors(output);
            // A stopped command is an error also without a generalFatalErrorMessage.
            if (Constants.TYPE_POWERSHELL.equals(configuration.getShellType()) && output.contains(COMMAND_STOPPED)) {
                closeSession();
                throw new ConnectorException("The command stopped before its end, output: " + output);
            }
            return output;

        } catch (TimeoutException | IOException e) {
            closeSession();
            if (e instanceof IOException) {
                LOG.error(e, "SSH shell connection failed. Closing session");
                throw new ConnectorIOException("SSH shell connection failed: " + e.getMessage(), e);
            }
            LOG.error("SSH shell command timed out. Closing session");
            throw new ConnectorIOException("SSH shell command timed out after "
                    + configuration.getSshResponseTimeout() + " seconds", e);
        } catch (ExecutionException e) {
            closeSession();
            Throwable cause = e.getCause() != null ? e.getCause() : e;
            LOG.error("Shell execution failed {0}", cause);
            throw new ConnectorIOException("Shell execution failed: " + cause.getMessage(), cause);
        } catch (InterruptedException e) {
            closeSession();
            LOG.error("Shell execution was interrupted {0}", e);
            throw new ConnectorIOException("Shell execution was interrupted ", e);
        }
    }


    private String runShellWithMarkers(String processedCommand, int timeoutSeconds) throws TimeoutException, IOException, ExecutionException, InterruptedException {
        String newLineSeparator = this.dynamicConfiguration.getSettings()
                .getScriptResponseSettings()
                .getResponseNewLineSeparator();

        String uuid = UUID.randomUUID().toString();
        String startMarker = "__COMMAND_START__" + uuid;
        String endMarker = "__COMMAND_DONE__" + uuid;

        String finalCommand = markedCommand(processedCommand, uuid);
        shellWriter.write(finalCommand.getBytes(Charset.forName(this.configuration.getRemoteCharset())));
        shellWriter.flush();

        ExecutorService executor = Executors.newSingleThreadExecutor();
        try {
            Callable<String> shellReadTask = () -> {
                StringBuilder outputBuilder = new StringBuilder();
                boolean insideCommandOutput = false;
                String line;

                while ((line = shellReader.readLine()) != null) {
                    LOG.ok("SHELL LINE: {0}", line);
                    // Windows PowerShell echoes each input line; the input splits the markers,
                    // so an echo carries the uuid but no whole marker.
                    if (Constants.TYPE_POWERSHELL.equals(configuration.getShellType())) {
                        line = TERMINAL_CONTROL_SEQUENCE.matcher(line).replaceAll("");
                        if (line.contains(uuid) && !line.contains(startMarker) && !line.contains(endMarker)) {
                            continue;
                        }
                    }

                    if (line.contains(startMarker)) {
                        insideCommandOutput = true;
                        continue;
                    }

                    if (line.contains(endMarker)) {
                        int markerIndex = line.indexOf(endMarker);
                        outputBuilder.append(line, 0, markerIndex);
                        break;
                    }

                    if (insideCommandOutput) {
                        outputBuilder.append(line).append(newLineSeparator);
                    }
                }

                if (line == null) {
                    throw new EOFException("The shell output ended before the end marker; output so far: "
                            + outputBuilder.toString().trim());
                }
                return outputBuilder.toString().trim();
            };

            Future<String> future = executor.submit(shellReadTask);
            return future.get(timeoutSeconds, TimeUnit.SECONDS);
        } finally {
            executor.shutdownNow();
        }

    }





    // PowerShell drops the rest of a line on a terminating error, so the command gets its own line
    // (no try block: it makes script errors fatal); Write-Host '' ends a last line without its end.
    private String markedCommand(String processedCommand, String uuid) {
        if (!Constants.TYPE_POWERSHELL.equals(configuration.getShellType())) {
            return "echo __COMMAND_START__" + uuid + " ; " + processedCommand
                    + " ; echo __COMMAND_DONE__" + uuid + "\r\n";
        }
        String fatalErrorMessage = this.dynamicConfiguration.getSettings().getSearchOperationSettings()
                .getGeneralFatalErrorMessage();
        String stoppedMessage = COMMAND_STOPPED;
        if (fatalErrorMessage != null && !fatalErrorMessage.isEmpty()) {
            stoppedMessage = fatalErrorMessage + " " + stoppedMessage;
        }
        return "echo ('__COMMAND_START__' + '" + uuid + "') ; $__CONNECTOR_COMMAND_COMPLETED__ = $false\r\n"
                + processedCommand + " ; $__CONNECTOR_COMMAND_COMPLETED__ = $true ; Write-Host '' # "
                + uuid + "\r\n"
                + "if (-not $__CONNECTOR_COMMAND_COMPLETED__) { Write-Output "
                + CommandProcessor.quotePowerShellLiteral(stoppedMessage) + " }"
                + " ; echo ('__COMMAND_DONE__' + '" + uuid + "')\r\n";
    }

    public void initSshClient(){
        if (ssh == null || !ssh.isConnected()) {
            DefaultConfig defaultConfig = new DefaultConfig();
            defaultConfig.setKeepAliveProvider(KeepAliveProvider.KEEP_ALIVE);
            ssh = new SSHClient(defaultConfig);
            ssh.setRemoteCharset(Charset.forName(this.configuration.getRemoteCharset()));
            ssh.setConnectTimeout(configuration.getConnectTimeout() * 1000);
            ssh.getConnection().getKeepAlive().setKeepAliveInterval(Constants.SSH_CLIENT_KEEP_ALIVE_INTERVAL);
            ssh.addHostKeyVerifier(hostKeyVerifier);
            try {
                ssh.connect(configuration.getHost(), configuration.getPort());
                LOG.info("Connecting to {0}", authManager.getConnectionDesc());
            } catch (IOException e) {
                LOG.error("Error creating SSH connection to {0}: {1}", authManager.getHostDesc(), e.getMessage());
                throw new ConnectionFailedException("Error creating SSH connection to " + authManager.getHostDesc() + ": " + e.getMessage(), e);
            }
        } else {
            LOG.ok("reusing Ssh client");
        }
    }

    public void handleErrors(String rawOutput) {
     String fatalErrorMsg = dynamicConfiguration.getSettings().getSearchOperationSettings().getGeneralFatalErrorMessage();
        if (fatalErrorMsg != null && !fatalErrorMsg.isEmpty() && rawOutput.contains(fatalErrorMsg)) {
            if (this.configuration.isUsePersistentShell()){
                closeSession();
            }
            LOG.error("Fatal error in response: {0}", rawOutput);
            throw new ConnectorException("Fatal error in response: " + rawOutput);
        }
    }

    public boolean isConnectionAlive(){
        return ssh != null && ssh.isConnected() && (session == null || session.isOpen());
    }

    public void disposeSshClient(){
        if (ssh != null && ssh.isConnected()){
            try {
                FlagSettings disposeScriptSettings = this.dynamicConfiguration.getSettings().getConnectorSettings().getDisposeScript();
                if (this.configuration.isUsePersistentShell() && disposeScriptSettings != null && disposeScriptSettings.isEnabled()){
                    LOG.info("Executing DisposeScript.");
                    // Only in an open shell; a failed script does not skip the disconnect.
                    if (session != null && session.isOpen()) {
                        try {
                            this.execViaShell(disposeScriptSettings.getValue());
                        } catch (RuntimeException e) {
                            LOG.error(e, "Dispose script failed, disconnecting anyway");
                        }
                    }
                }
                LOG.info("Disposing SSHClient");
                ssh.disconnect();
            } catch (IOException e) {
                LOG.error("Exception occurred while disposing SSHClient: " + e);
            }
        }
    }

    public void startSession() {
        initSshClient();
        if (ssh != null && ssh.isConnected() && !ssh.isAuthenticated()) {
            authManager.authenticate(ssh);
        }
        if (session != null && !session.isOpen()) {
            closeSession();
        }
        try {
            if (ssh != null && ssh.isConnected() && session == null) {
                session = ssh.startSession();
                if (configuration.isUsePersistentShell()) {

                    shell = session.startShell();
                    shellWriter = shell.getOutputStream();
                    shellReader = new BufferedReader(new InputStreamReader(
                            shell.getInputStream(),
                            Charset.forName(configuration.getRemoteCharset())
                    ));
                    logErrorOutput(shell.getErrorStream());

                    String preloadScriptPath = "";
                    FlagSettings preloadScriptSettings = this.dynamicConfiguration.getSettings().getConnectorSettings().getPreloadScript();
                    if (preloadScriptSettings != null && preloadScriptSettings.isEnabled()){
                        preloadScriptPath = preloadScriptSettings.getValue();
                        if (preloadScriptPath != null && !preloadScriptPath.isEmpty()){
                            executePreloadScript(preloadScriptPath, preloadScriptSettings);
                        }
                    }
                }
            }
        } catch (Exception e) {
            closeSession();
            throw new ConnectionFailedException("Error starting SSH session/shell: " + e.getMessage(), e);
        }
    }

    // Unread stderr fills the channel window (about 2 MB in one command) and stops stdout as well.
    // Debug level only: a shell's error messages can quote the command line with its values.
    private void logErrorOutput(InputStream errorStream) {
        Thread reader = new Thread(() -> {
            try (Reader text = new InputStreamReader(errorStream, Charset.forName(configuration.getRemoteCharset()))) {
                char[] chunk = new char[8192];
                int length;
                while ((length = text.read(chunk)) != -1) {
                    LOG.ok("SHELL STDERR: {0}", new String(chunk, 0, length).trim());
                }
            } catch (IOException e) {
                LOG.ok("Shell error output closed: {0}", e.getMessage());
            }
        }, "ssh-shell-stderr");
        reader.setDaemon(true);
        reader.start();
    }

    private void executePreloadScript(String preloadScriptPath,FlagSettings preloadScriptSettings) {
        if (preloadScriptPath != null && !preloadScriptPath.isEmpty()) {
            String command = ". '" + preloadScriptPath + "'";
            try {
                LOG.info("executing preload script {0}", command);
                String output = runShellWithMarkers(command, configuration.getSshResponseTimeout());

                if (Objects.equals(output, preloadScriptSettings.getSuccessReturnValue())) {
                    LOG.ok("Preload script executed successfully: {0}", preloadScriptPath);

                } else {
                    LOG.error("Preload script produced unexpected output:\n{0}", output);
                    closeSession();
                    throw new ConnectorIOException("Unexpected output during preload script execution:\n" + output);
                }

            } catch (Exception e) {
                LOG.error("Failed to execute preload script: {0} {1}", e.getMessage(), e);
                closeSession();
                throw new ConnectionFailedException("Failed to execute preload script: " + e.getMessage(), e);
            }
        }
    }


    public void closeSession() {
        if (session == null) return;

        try {
            if (ssh.isConnected() && session.isOpen()) {
                session.close();
            }
        } catch (Exception e) {
            LOG.warn("Error closing session: {0}", e.getMessage());
        } finally {
            session = null;
        }
    }
}
