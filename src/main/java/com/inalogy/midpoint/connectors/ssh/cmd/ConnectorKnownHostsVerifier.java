package com.inalogy.midpoint.connectors.ssh.cmd;

import java.io.IOException;
import java.io.StringReader;
import java.security.PublicKey;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

import org.identityconnectors.framework.common.exceptions.ConfigurationException;

import net.schmizz.sshj.common.KeyType;
import net.schmizz.sshj.transport.verification.HostKeyVerifier;
import net.schmizz.sshj.transport.verification.OpenSSHKnownHosts;

/**
 * This class implements the HostKeyVerifier interface from the SSHJ library.
 * It provides a means to handle verification of known hosts for SSH connections.
 *
 */
public class ConnectorKnownHostsVerifier implements HostKeyVerifier  {
    private final List<OpenSSHKnownHosts.KnownHostEntry> entries = new ArrayList<>();

    public ConnectorKnownHostsVerifier parse(final String[] knownHosts) {
        if (knownHosts == null) {
            return this;
        }
        for (String knownHost : knownHosts) {
            try {
                final OpenSSHKnownHosts hosts = new OpenSSHKnownHosts(new StringReader(knownHost));
                for ( OpenSSHKnownHosts.KnownHostEntry entry : hosts.entries() ) {
                    if (entry != null) {
                        entries.add(entry);
                    }
                }
            } catch (IOException e) {
                throw new ConfigurationException("Error parsing known hosts entry "+knownHost+": "+e.getMessage(), e);
            }
        }

        return this;
    }

    private boolean acceptAnyHostKey;

    /** Whether any host key is accepted when there is no known hosts entry. */
    public ConnectorKnownHostsVerifier acceptAnyHostKey(boolean acceptAnyHostKey) {
        this.acceptAnyHostKey = acceptAnyHostKey;
        return this;
    }

    /** Blank, comment and unreadable lines are entries too, ones that match no host. */
    public boolean hasEntries() {
        for (OpenSSHKnownHosts.KnownHostEntry entry : entries) {
            if (entry instanceof OpenSSHKnownHosts.HostEntry) {
                return true;
            }
        }
        return false;
    }


    @Override
    public boolean verify(String hostname, int port, PublicKey key) {
        if (!hasEntries()) {
            return acceptAnyHostKey;
        }

        final KeyType type = KeyType.fromKey(key);
        if (type == KeyType.UNKNOWN) {
            return false;
        }

        for (OpenSSHKnownHosts.KnownHostEntry entry : entries) {
            try {
                // known_hosts names hosts in lower case, as [host]:port for a port other than 22.
                String host = hostname.toLowerCase(Locale.ROOT);
                String hostWithPort = "[" + host + "]:" + port;
                if ((entry.appliesTo(type, host) || entry.appliesTo(type, hostWithPort)) && entry.verify(key)) {
                    return true;
                }
            } catch (IOException e) {
                throw new ConfigurationException("Error verifying known hosts entry "+e+": "+e.getMessage(), e);
            }
        }
        return false;
    }

    @Override
    public List<String> findExistingAlgorithms(String s, int i) {
        return null;
    }
}