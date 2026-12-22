package io.aawireless.wirelessaamanipulator.hud;

import java.net.URL;
import java.io.*;
import java.util.zip.*;
import org.junit.Test;
import static org.junit.Assert.*;

public class GatsoDownloadTest {
    @Test public void checkEveryRedirectOrigin() throws Exception {
        assertTrue(GatsoUpdater.allowed(new URL("https://release-assets.githubusercontent.com/path")));
        for (String bad : new String[]{"http://github.com", "https://127.0.0.1", "https://github.com.invalid",
                "https://example.org@github.com", "https://github.com:8080"}) {
            assertFalse(GatsoUpdater.allowed(new URL(bad)));
        }
    }

    @Test public void exactEntryAndByteLimits() throws Exception {
        ByteArrayOutputStream archive = new ByteArrayOutputStream();
        try (ZipOutputStream zip = new ZipOutputStream(archive)) {
            zip.putNextEntry(new ZipEntry("badGATSO_ALL.csv"));
            zip.write(1);
            zip.putNextEntry(new ZipEntry("nested/GATSO_ALL.csv"));
            zip.write(2);
        }
        ByteArrayOutputStream csv = new ByteArrayOutputStream();
        assertTrue(GatsoUpdater.extractEntry(archive.toByteArray(), "GATSO_ALL.csv", csv));
        assertArrayEquals(new byte[]{2}, csv.toByteArray());
        assertThrows(IOException.class, () -> GatsoUpdater.readLimited(new ByteArrayInputStream(new byte[5]), 4));
    }
}
