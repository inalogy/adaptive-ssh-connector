package com.inalogy.midpoint.connectors.ssh.unit;

import com.inalogy.midpoint.connectors.ssh.AdaptiveSshConfiguration;

import org.identityconnectors.common.security.GuardedString;
import org.testng.Assert;
import org.testng.annotations.Test;

import java.nio.charset.Charset;
import java.nio.file.Paths;

@Test(groups = "unit")
public class AdaptiveSshConfigurationTest {

    private String schemaPath() {
        return Paths.get("src/test/resources/unit/schema-basic.json").toAbsolutePath().toString();
    }

    private String dynConfigPath() {
        return Paths.get("src/test/resources/unit/dynconfig-exchange-basic.json").toAbsolutePath().toString();
    }

    private AdaptiveSshConfiguration validConfig() {
        AdaptiveSshConfiguration cfg = new AdaptiveSshConfiguration();
        cfg.setHost("localhost");
        cfg.setPort(22);
        cfg.setUsername("testuser");
        cfg.setPassword(new GuardedString("testpass".toCharArray()));
        cfg.setSchemaFilePath(schemaPath());
        cfg.setDynamicConfigurationFilePath(dynConfigPath());
        cfg.setAuthenticationScheme("password");
        cfg.setRemoteCharset("UTF-8");
        cfg.setConnectTimeout(10);
        cfg.setKnownHosts(new String[]{OTHER_HOST_KEY});
        return cfg;
    }

    private static final String OTHER_HOST_KEY =
            "localhost ssh-ed25519 AAAAC3NzaC1lZDI1NTE5AAAAIFu9aJ2048HRmo2Yf11UjLyVpX3CGliEqiTEvHfIBotL";

    @Test
    public void testValidate_noKnownHosts_failsNamingTheOptOut() {
        AdaptiveSshConfiguration cfg = validConfig();
        cfg.setKnownHosts(null);
        IllegalArgumentException thrown = Assert.expectThrows(IllegalArgumentException.class, cfg::validate);
        Assert.assertTrue(thrown.getMessage().contains("acceptAnyHostKey"), thrown.getMessage());
    }

    @Test
    public void testValidate_blankKnownHosts_fails() {
        AdaptiveSshConfiguration cfg = validConfig();
        cfg.setKnownHosts(new String[]{" "});
        Assert.expectThrows(IllegalArgumentException.class, cfg::validate);
    }

    @Test
    public void testValidate_noKnownHostsButAcceptAnyHostKey_succeeds() {
        AdaptiveSshConfiguration cfg = validConfig();
        cfg.setKnownHosts(null);
        cfg.setAcceptAnyHostKey(true);
        cfg.validate();
    }

    @Test
    public void testValidate_validPasswordAuth_succeeds() {
        validConfig().validate();
    }

    @Test(expectedExceptions = IllegalArgumentException.class)
    public void testValidate_nullHost_throws() {
        AdaptiveSshConfiguration cfg = validConfig();
        cfg.setHost(null);
        cfg.validate();
    }

    @Test(expectedExceptions = IllegalArgumentException.class)
    public void testValidate_blankHost_throws() {
        AdaptiveSshConfiguration cfg = validConfig();
        cfg.setHost("   ");
        cfg.validate();
    }

    @Test(expectedExceptions = IllegalArgumentException.class)
    public void testValidate_portZero_throws() {
        AdaptiveSshConfiguration cfg = validConfig();
        cfg.setPort(0);
        cfg.validate();
    }

    @Test(expectedExceptions = IllegalArgumentException.class)
    public void testValidate_portNegative_throws() {
        AdaptiveSshConfiguration cfg = validConfig();
        cfg.setPort(-1);
        cfg.validate();
    }

    @Test(expectedExceptions = IllegalArgumentException.class)
    public void testValidate_portExceedsMax_throws() {
        AdaptiveSshConfiguration cfg = validConfig();
        cfg.setPort(70000);
        cfg.validate();
    }

    @Test(expectedExceptions = IllegalArgumentException.class)
    public void testValidate_nullUsername_throws() {
        AdaptiveSshConfiguration cfg = validConfig();
        cfg.setUsername(null);
        cfg.validate();
    }

    @Test(expectedExceptions = IllegalArgumentException.class)
    public void testValidate_nullSchemaFilePath_throws() {
        AdaptiveSshConfiguration cfg = validConfig();
        cfg.setSchemaFilePath(null);
        cfg.validate();
    }

    @Test(expectedExceptions = IllegalArgumentException.class)
    public void testValidate_nonExistentSchemaFile_throws() {
        AdaptiveSshConfiguration cfg = validConfig();
        cfg.setSchemaFilePath("/nonexistent/schema.json");
        cfg.validate();
    }

    @Test(expectedExceptions = IllegalArgumentException.class)
    public void testValidate_nullDynamicConfigPath_throws() {
        AdaptiveSshConfiguration cfg = validConfig();
        cfg.setDynamicConfigurationFilePath(null);
        cfg.validate();
    }

    @Test(expectedExceptions = IllegalArgumentException.class)
    public void testValidate_nonExistentDynamicConfigFile_throws() {
        AdaptiveSshConfiguration cfg = validConfig();
        cfg.setDynamicConfigurationFilePath("/nonexistent/config.json");
        cfg.validate();
    }

    @Test(expectedExceptions = IllegalArgumentException.class)
    public void testValidate_passwordAuth_nullPassword_throws() {
        AdaptiveSshConfiguration cfg = validConfig();
        cfg.setPassword(null);
        cfg.validate();
    }

    @Test(expectedExceptions = IllegalArgumentException.class)
    public void testValidate_unsupportedAuthScheme_throws() {
        AdaptiveSshConfiguration cfg = validConfig();
        cfg.setAuthenticationScheme("kerberos");
        cfg.validate();
    }

    @Test(expectedExceptions = IllegalArgumentException.class)
    public void testValidate_unsupportedCharset_throws() {
        AdaptiveSshConfiguration cfg = validConfig();
        cfg.setRemoteCharset("EBCDIC");
        cfg.validate();
    }

    @Test
    public void testValidate_oemCodePages_succeedAndEncodeLikeTheConsole() {
        for (String charset : new String[]{"IBM437", "IBM850"}) {
            AdaptiveSshConfiguration cfg = validConfig();
            cfg.setRemoteCharset(charset);
            cfg.validate();
        }
        byte[] bytes = "Grüße".getBytes(Charset.forName("IBM437"));
        Assert.assertEquals(bytes, new byte[]{'G', 'r', (byte) 0x81, (byte) 0xE1, 'e'});
    }

    @Test
    public void testValidate_allSupportedCharsets_succeed() {
        for (String charset : AdaptiveSshConfiguration.SUPPORTED_CHARSETS) {
            AdaptiveSshConfiguration cfg = validConfig();
            cfg.setRemoteCharset(charset);
            cfg.validate();
        }
    }

    @Test(expectedExceptions = IllegalArgumentException.class)
    public void testValidate_connectTimeoutZero_throws() {
        AdaptiveSshConfiguration cfg = validConfig();
        cfg.setConnectTimeout(0);
        cfg.validate();
    }

    @Test(expectedExceptions = IllegalArgumentException.class)
    public void testValidate_connectTimeoutTooHigh_throws() {
        AdaptiveSshConfiguration cfg = validConfig();
        cfg.setConnectTimeout(301);
        cfg.validate();
    }

    @Test
    public void testValidate_connectTimeoutBoundary_succeeds() {
        AdaptiveSshConfiguration cfg = validConfig();
        cfg.setConnectTimeout(1);
        cfg.validate();

        cfg.setConnectTimeout(300);
        cfg.validate();
    }
}
