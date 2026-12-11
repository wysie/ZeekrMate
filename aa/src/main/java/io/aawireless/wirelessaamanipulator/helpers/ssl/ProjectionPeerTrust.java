package io.aawireless.wirelessaamanipulator.helpers.ssl;

import android.Manifest;
import android.bluetooth.BluetoothDevice;
import android.content.Context;
import android.content.pm.PackageManager;
import android.os.Build;
import androidx.core.content.ContextCompat;
import java.security.MessageDigest;
import java.util.function.BooleanSupplier;
import java.security.NoSuchAlgorithmException;
import java.security.cert.CertificateException;
import java.security.cert.X509Certificate;
import javax.net.ssl.X509TrustManager;

/** Exact leaf-certificate pins. The local Android Auto app and the paired receiver have separate roles. */
public final class ProjectionPeerTrust implements X509TrustManager {
    interface Verify { void fingerprint(String value) throws CertificateException; }

    private final boolean expectsClient;
    private final Verify verify;

    private ProjectionPeerTrust(boolean expectsClient, Verify verify) {
        this.expectsClient = expectsClient;
        this.verify = verify;
    }

    static ProjectionPeerTrust localPhone(X509Certificate installedIdentity) throws CertificateException {
        if (installedIdentity == null) throw new CertificateException("Android Auto phone certificate unavailable.");
        String expected = fingerprint(installedIdentity);
        return new ProjectionPeerTrust(false, actual -> {
            if (!expected.equals(actual)) throw new CertificateException("Android Auto phone certificate changed.");
        });
    }

    public static ProjectionPeerTrust headUnit(Context context, BluetoothDevice device, ProjectionPeerStore.Channel channel) {
        return headUnit(new ProjectionPeerStore(context), device.getAddress(), channel, () -> {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S && ContextCompat.checkSelfPermission(context,
                    Manifest.permission.BLUETOOTH_CONNECT) != PackageManager.PERMISSION_GRANTED) return false;
            try {
                return device.getBondState() == BluetoothDevice.BOND_BONDED;
            } catch (SecurityException revokedDuringHandshake) {
                return false;
            }
        });
    }

    static ProjectionPeerTrust headUnit(ProjectionPeerStore store, String address, ProjectionPeerStore.Channel channel,
            BooleanSupplier bonded) {
        return new ProjectionPeerTrust(true, actual -> {
            if (!bonded.getAsBoolean()) throw new CertificateException("Pair the head unit over Bluetooth first.");
            store.check(address, channel, actual);
        });
    }

    static String fingerprint(X509Certificate cert) throws CertificateException {
        final byte[] digest;
        try {
            digest = MessageDigest.getInstance("SHA-256").digest(cert.getEncoded());
        } catch (NoSuchAlgorithmException e) {
            throw new CertificateException("SHA-256 is unavailable.", e);
        }
        StringBuilder hex = new StringBuilder(digest.length * 2);
        for (byte b : digest) {
            hex.append(Character.forDigit((b >>> 4) & 15, 16));
            hex.append(Character.forDigit(b & 15, 16));
        }
        return hex.toString();
    }

    private void check(X509Certificate[] chain, boolean client) throws CertificateException {
        if (client != expectsClient || chain == null || chain.length == 0 || chain[0] == null) {
            throw new CertificateException("Missing or unexpected projection peer certificate.");
        }
        chain[0].checkValidity();
        verify.fingerprint(fingerprint(chain[0]));
    }

    @Override public void checkClientTrusted(X509Certificate[] chain, String authType) throws CertificateException {
        check(chain, true);
    }

    @Override public void checkServerTrusted(X509Certificate[] chain, String authType) throws CertificateException {
        check(chain, false);
    }

    @Override public X509Certificate[] getAcceptedIssuers() { return new X509Certificate[0]; }
}
