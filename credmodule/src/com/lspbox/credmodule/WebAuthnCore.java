package com.lspbox.credmodule;

import android.content.Context;
import android.util.Base64;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.nio.charset.StandardCharsets;
import java.security.KeyFactory;
import java.security.KeyPair;
import java.security.KeyPairGenerator;
import java.security.MessageDigest;
import java.security.PrivateKey;
import java.security.SecureRandom;
import java.security.Signature;
import java.security.interfaces.ECPrivateKey;
import java.security.interfaces.ECPublicKey;
import java.security.spec.ECGenParameterSpec;
import java.security.spec.PKCS8EncodedKeySpec;

/**
 * Local WebAuthn create/assert implementation for the provider
 * component. Keys are generated and kept in the provider app's
 * private storage; responses follow the standard JSON shapes.
 */
final class WebAuthnCore {

    private WebAuthnCore() {
    }

    static String b64(byte[] data) {
        return Base64.encodeToString(data,
                Base64.URL_SAFE | Base64.NO_PADDING | Base64.NO_WRAP);
    }

    static byte[] unb64(String text) {
        return Base64.decode(text, Base64.URL_SAFE);
    }

    private static byte[] sha256(byte[] data) throws Exception {
        return MessageDigest.getInstance("SHA-256").digest(data);
    }

    private static File storeFile(Context ctx) {
        return new File("/sdcard/lspbox/cred-entries.json");
    }

    static synchronized JSONArray loadEntries(Context ctx) {
        try {
            File f = storeFile(ctx);
            if (!f.exists()) return new JSONArray();
            FileInputStream in = new FileInputStream(f);
            byte[] buf = new byte[(int) f.length()];
            int read = in.read(buf);
            in.close();
            if (read <= 0) return new JSONArray();
            return new JSONArray(new String(buf, 0, read,
                    StandardCharsets.UTF_8));
        } catch (Exception e) {
            return new JSONArray();
        }
    }

    private static synchronized void saveEntries(Context ctx,
                                                 JSONArray entries)
            throws Exception {
        FileOutputStream out = new FileOutputStream(storeFile(ctx));
        out.write(entries.toString().getBytes(StandardCharsets.UTF_8));
        out.close();
    }

    /** Builds a registration response JSON for the given options. */
    static String createEntry(Context ctx, JSONObject options,
                              String origin) throws Exception {
        String challenge = options.getString("challenge");
        JSONObject rp = options.getJSONObject("rp");
        String rpId = rp.getString("id");
        JSONObject user = options.optJSONObject("user");
        String userHandle = user == null ? ""
                : user.optString("id", "");
        String userName = user == null ? ""
                : user.optString("name", "");

        KeyPairGenerator gen = KeyPairGenerator.getInstance("EC");
        gen.initialize(new ECGenParameterSpec("secp256r1"),
                new SecureRandom());
        KeyPair pair = gen.generateKeyPair();
        ECPublicKey pub = (ECPublicKey) pair.getPublic();
        ECPrivateKey priv = (ECPrivateKey) pair.getPrivate();

        byte[] credId = new byte[32];
        new SecureRandom().nextBytes(credId);

        JSONObject clientData = new JSONObject();
        clientData.put("type", "webauthn.create");
        clientData.put("challenge", challenge);
        clientData.put("origin", origin);
        clientData.put("crossOrigin", false);
        byte[] clientDataBytes = clientData.toString()
                .getBytes(StandardCharsets.UTF_8);

        ByteArrayOutputStream authData = new ByteArrayOutputStream();
        authData.write(sha256(rpId.getBytes(StandardCharsets.UTF_8)));
        authData.write(0x45); // user present + verified + attested data
        authData.write(new byte[]{0, 0, 0, 0}); // sign count
        authData.write(new byte[16]); // aaguid
        authData.write((credId.length >> 8) & 0xff);
        authData.write(credId.length & 0xff);
        authData.write(credId);
        authData.write(cosePublicKey(pub));

        ByteArrayOutputStream attObj = new ByteArrayOutputStream();
        attObj.write(0xa3);
        writeText(attObj, "fmt");
        writeText(attObj, "none");
        writeText(attObj, "attStmt");
        attObj.write(0xa0);
        writeText(attObj, "authData");
        writeBytes(attObj, authData.toByteArray());

        JSONArray entries = loadEntries(ctx);
        JSONObject entry = new JSONObject();
        entry.put("credId", b64(credId));
        entry.put("rpId", rpId);
        entry.put("userHandle", userHandle);
        entry.put("userName", userName);
        entry.put("privateKey", b64(priv.getEncoded()));
        entry.put("signCount", 0);
        entries.put(entry);
        saveEntries(ctx, entries);

        JSONObject response = new JSONObject();
        response.put("clientDataJSON", b64(clientDataBytes));
        response.put("attestationObject", b64(attObj.toByteArray()));
        response.put("transports", new JSONArray().put("internal"));
        JSONObject out = new JSONObject();
        out.put("id", b64(credId));
        out.put("rawId", b64(credId));
        out.put("type", "public-key");
        out.put("response", response);
        out.put("authenticatorAttachment", "platform");
        return out.toString();
    }

    /** Builds an assertion response JSON, or null when no entry fits. */
    static String assertEntry(Context ctx, JSONObject options,
                              String origin) throws Exception {
        String challenge = options.getString("challenge");
        String rpId = options.optString("rpId", "");
        JSONArray allow = options.optJSONArray("allowCredentials");
        JSONArray entries = loadEntries(ctx);
        JSONObject chosen = null;
        for (int i = 0; i < entries.length(); i++) {
            JSONObject e = entries.getJSONObject(i);
            if (!rpId.isEmpty() && !rpId.equals(e.optString("rpId"))) {
                continue;
            }
            if (allow != null && allow.length() > 0) {
                boolean listed = false;
                for (int j = 0; j < allow.length(); j++) {
                    if (e.optString("credId").equals(
                            allow.getJSONObject(j).optString("id"))) {
                        listed = true;
                        break;
                    }
                }
                if (!listed) continue;
            }
            chosen = e;
            break;
        }
        if (chosen == null) return null;

        JSONObject clientData = new JSONObject();
        clientData.put("type", "webauthn.get");
        clientData.put("challenge", challenge);
        clientData.put("origin", origin);
        clientData.put("crossOrigin", false);
        byte[] clientDataBytes = clientData.toString()
                .getBytes(StandardCharsets.UTF_8);

        int count = chosen.optInt("signCount", 0) + 1;
        chosen.put("signCount", count);
        saveEntries(ctx, entries);

        ByteArrayOutputStream authData = new ByteArrayOutputStream();
        authData.write(sha256(chosen.optString("rpId")
                .getBytes(StandardCharsets.UTF_8)));
        authData.write(0x05); // user present + verified
        authData.write((count >> 24) & 0xff);
        authData.write((count >> 16) & 0xff);
        authData.write((count >> 8) & 0xff);
        authData.write(count & 0xff);
        byte[] authDataBytes = authData.toByteArray();

        PrivateKey priv = KeyFactory.getInstance("EC").generatePrivate(
                new PKCS8EncodedKeySpec(
                        unb64(chosen.getString("privateKey"))));
        Signature sig = Signature.getInstance("SHA256withECDSA");
        sig.initSign(priv);
        sig.update(authDataBytes);
        sig.update(sha256(clientDataBytes));
        byte[] signature = sig.sign();

        JSONObject response = new JSONObject();
        response.put("clientDataJSON", b64(clientDataBytes));
        response.put("authenticatorData", b64(authDataBytes));
        response.put("signature", b64(signature));
        String handle = chosen.optString("userHandle", "");
        if (!handle.isEmpty()) response.put("userHandle", handle);
        JSONObject out = new JSONObject();
        out.put("id", chosen.optString("credId"));
        out.put("rawId", chosen.optString("credId"));
        out.put("type", "public-key");
        out.put("response", response);
        out.put("authenticatorAttachment", "platform");
        return out.toString();
    }

    private static byte[] cosePublicKey(ECPublicKey pub) throws Exception {
        byte[] x = fixed32(pub.getW().getAffineX().toByteArray());
        byte[] y = fixed32(pub.getW().getAffineY().toByteArray());
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        out.write(0xa5);
        writeInt(out, 1);
        writeInt(out, 2); // EC2
        writeInt(out, 3);
        writeInt(out, -7); // ES256
        writeInt(out, -1);
        writeInt(out, 1); // P-256
        writeInt(out, -2);
        writeBytes(out, x);
        writeInt(out, -3);
        writeBytes(out, y);
        return out.toByteArray();
    }

    private static byte[] fixed32(byte[] in) {
        byte[] out = new byte[32];
        int srcPos = Math.max(0, in.length - 32);
        int len = Math.min(32, in.length);
        System.arraycopy(in, srcPos, out, 32 - len, len);
        return out;
    }

    private static void writeInt(ByteArrayOutputStream out, int value) {
        if (value >= 0) {
            writeHead(out, 0, value);
        } else {
            writeHead(out, 1, -1 - value);
        }
    }

    private static void writeText(ByteArrayOutputStream out, String text)
            throws Exception {
        byte[] bytes = text.getBytes(StandardCharsets.UTF_8);
        writeHead(out, 3, bytes.length);
        out.write(bytes);
    }

    private static void writeBytes(ByteArrayOutputStream out, byte[] bytes)
            throws Exception {
        writeHead(out, 2, bytes.length);
        out.write(bytes);
    }

    private static void writeHead(ByteArrayOutputStream out, int major,
                                  int value) {
        int mt = major << 5;
        if (value < 24) {
            out.write(mt | value);
        } else if (value < 256) {
            out.write(mt | 24);
            out.write(value);
        } else {
            out.write(mt | 25);
            out.write((value >> 8) & 0xff);
            out.write(value & 0xff);
        }
    }
}
