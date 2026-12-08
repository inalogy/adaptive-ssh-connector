package com.inalogy.midpoint.connectors.ssh.unit;

import com.inalogy.midpoint.connectors.ssh.cmd.ConnectorKnownHostsVerifier;

import org.testng.Assert;
import org.testng.annotations.Test;

import java.security.KeyPairGenerator;
import java.security.PublicKey;

@Test(groups = "unit")
public class ConnectorKnownHostsVerifierTest {

    private static final String OTHER_HOST_KEY =
            "localhost ssh-ed25519 AAAAC3NzaC1lZDI1NTE5AAAAIFu9aJ2048HRmo2Yf11UjLyVpX3CGliEqiTEvHfIBotL";

    private PublicKey someKey() throws Exception {
        return KeyPairGenerator.getInstance("RSA").generateKeyPair().getPublic();
    }

    @Test
    public void testNoEntries_rejectsAnyKey() throws Exception {
        Assert.assertFalse(new ConnectorKnownHostsVerifier().parse(null).verify("localhost", 22, someKey()));
    }

    @Test
    public void testNoEntriesAndAcceptAnyHostKey_acceptsAnyKey() throws Exception {
        Assert.assertTrue(new ConnectorKnownHostsVerifier().parse(null).acceptAnyHostKey(true)
                .verify("localhost", 22, someKey()));
    }

    @Test
    public void testEntriesAndAcceptAnyHostKey_otherKeyRejected() throws Exception {
        Assert.assertFalse(new ConnectorKnownHostsVerifier().parse(new String[]{OTHER_HOST_KEY})
                .acceptAnyHostKey(true).verify("localhost", 22, someKey()));
    }

    @Test
    public void testBlankLine_isNoEntry() {
        Assert.assertFalse(new ConnectorKnownHostsVerifier().parse(new String[]{" "}).hasEntries());
        Assert.assertTrue(new ConnectorKnownHostsVerifier().parse(new String[]{OTHER_HOST_KEY}).hasEntries());
    }
}
