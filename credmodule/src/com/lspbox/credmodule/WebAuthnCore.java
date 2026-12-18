package com.lspbox.credmodule;

import android.content.Context;
import android.util.Base64;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.math.BigInteger;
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
import java.security.interfaces.RSAPrivateKey;
import java.security.interfaces.RSAPublicKey;
import java.security.spec.ECGenParameterSpec;
import java.security.spec.PKCS8EncodedKeySpec;
import java.security.spec.RSAKeyGenParameterSpec;

/**
 * Local WebAuthn create/assert core shared by the in-process module
 * and the provider component. Standard JSON shapes in and out;
 * entries persist in the shared lspbox store so both routes see
 * the same credentials.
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
        File shared = new File("/sdcard/lspbox");
        if (shared.isDirectory() || shared.mkdirs()) {
            if (shared.canWrite()) {
                return new File(shared, "cred-entries.json");
            }
        }
        // Native installs cannot create the shared directory under
        // scoped storage; fall back to app-private storage. Inside
        // the container the shared path is writable and stays the
        // common store between module and provider.
        File dir = new File(ctx.getFilesDir(), "lspbox");
        if (!dir.isDirectory()) dir.mkdirs();
        return new File(dir, "cred-entries.json");
    }

    static synchronized JSONArray loadEntries(Context ctx) {
        File f = storeFile(ctx);
        JSONArray parsed = readEntries(f);
        if (parsed != null) return parsed;
        JSONArray backup = readEntries(
                new File(f.getParentFile(), "cred-entries.json.bak"));
        return backup == null ? new JSONArray() : backup;
    }

    private static JSONArray readEntries(File f) {
        try {
            if (!f.exists() || f.length() == 0) return null;
            ByteArrayOutputStream buf = new ByteArrayOutputStream();
            FileInputStream in = new FileInputStream(f);
            byte[] chunk = new byte[8192];
            int n;
            while ((n = in.read(chunk)) > 0) buf.write(chunk, 0, n);
            in.close();
            return new JSONArray(new String(buf.toByteArray(),
                    StandardCharsets.UTF_8));
        } catch (Exception e) {
            return null;
        }
    }

    private static synchronized void saveEntries(Context ctx,
                                                 JSONArray entries)
            throws Exception {
        File f = storeFile(ctx);
        File dir = f.getParentFile();
        if (dir != null && !dir.exists()) dir.mkdirs();
        File tmp = new File(dir, "cred-entries.json.tmp");
        FileOutputStream out = new FileOutputStream(tmp);
        out.write(entries.toString().getBytes(StandardCharsets.UTF_8));
        out.getFD().sync();
        out.close();
        if (f.exists()) {
            File bak = new File(dir, "cred-entries.json.bak");
            if (bak.exists()) bak.delete();
            f.renameTo(bak);
        }
        if (!tmp.renameTo(f)) {
            FileOutputStream direct = new FileOutputStream(f);
            direct.write(entries.toString()
                    .getBytes(StandardCharsets.UTF_8));
            direct.close();
            tmp.delete();
        }
    }

    static int entryCount(Context ctx) {
        return loadEntries(ctx).length();
    }

    /** Entries matching an assertion request, newest first. */
    static JSONArray matchingEntries(Context ctx, JSONObject options)
            throws Exception {
        String rpId = options.optString("rpId", "");
        JSONArray allow = options.optJSONArray("allowCredentials");
        JSONArray entries = loadEntries(ctx);
        JSONArray out = new JSONArray();
        for (int i = entries.length() - 1; i >= 0; i--) {
            JSONObject e = entries.getJSONObject(i);
            if (matches(e, rpId, allow)) out.put(e);
        }
        return out;
    }

    private static boolean matches(JSONObject e, String rpId,
                                   JSONArray allow) {
        boolean listed = false;
        boolean hasAllow = allow != null && allow.length() > 0;
        if (hasAllow) {
            for (int j = 0; j < allow.length(); j++) {
                JSONObject item = allow.optJSONObject(j);
                if (item != null && e.optString("credId")
                        .equals(item.optString("id"))) {
                    listed = true;
                    break;
                }
            }
            if (!listed) return false;
        }
        if (!rpId.isEmpty() && !rpId.equals(e.optString("rpId"))) {
            return false;
        }
        // Without an allow list only discoverable credentials may
        // be offered; older entries predate the flag and were all
        // created as discoverable in practice.
        if (!hasAllow && e.has("discoverable")
                && !e.optBoolean("discoverable", true)) {
            return false;
        }
        return true;
    }

    static synchronized boolean deleteEntry(Context ctx,
                                            String credId)
            throws Exception {
        JSONArray entries = loadEntries(ctx);
        JSONArray kept = new JSONArray();
        boolean removed = false;
        for (int i = 0; i < entries.length(); i++) {
            JSONObject e = entries.getJSONObject(i);
            if (credId.equals(e.optString("credId"))) {
                removed = true;
            } else {
                kept.put(e);
            }
        }
        if (removed) saveEntries(ctx, kept);
        return removed;
    }

    /** Builds a registration response JSON for the given options. */
    static String createEntry(Context ctx, JSONObject options,
                              String origin) throws Exception {
        String challenge = options.optString("challenge", "");
        if (challenge.isEmpty()) {
            throw new IllegalArgumentException("challenge missing");
        }
        JSONObject rp = options.optJSONObject("rp");
        String rpId = rp == null ? options.optString("rpId", "")
                : rp.optString("id", "");
        if (rpId.isEmpty()) {
            throw new IllegalArgumentException("rp id missing");
        }
        JSONObject user = options.optJSONObject("user");
        String userHandle = user == null ? ""
                : user.optString("id", "");
        String userName = user == null ? ""
                : user.optString("name", "");
        String displayName = user == null ? ""
                : user.optString("displayName", userName);
        if (!userHandle.isEmpty()) {
            // Validate it is base64url; throws on garbage.
            unb64(userHandle);
        }

        int alg = chooseAlg(options);
        JSONObject selection =
                options.optJSONObject("authenticatorSelection");
        String resident = selection == null ? ""
                : selection.optString("residentKey", "");
        boolean requireResident = selection != null
                && selection.optBoolean("requireResidentKey", false);
        boolean discoverable = requireResident
                || "required".equals(resident)
                || "preferred".equals(resident)
                || resident.isEmpty();
        String userVerification = selection == null ? ""
                : selection.optString("userVerification", "");

        JSONArray entries = loadEntries(ctx);
        JSONArray exclude = options.optJSONArray("excludeCredentials");
        if (exclude != null) {
            for (int i = 0; i < exclude.length(); i++) {
                String id = exclude.optJSONObject(i) == null ? ""
                        : exclude.optJSONObject(i).optString("id");
                for (int j = 0; j < entries.length(); j++) {
                    JSONObject e = entries.getJSONObject(j);
                    if (rpId.equals(e.optString("rpId"))
                            && id.equals(e.optString("credId"))) {
                        throw new IllegalStateException(
                                "credential already registered");
                    }
                }
            }
        }

        KeyPair pair;
        byte[] coseKey;
        if (alg == -257) {
            KeyPairGenerator gen = KeyPairGenerator.getInstance("RSA");
            gen.initialize(new RSAKeyGenParameterSpec(2048,
                    RSAKeyGenParameterSpec.F4), new SecureRandom());
            pair = gen.generateKeyPair();
            coseKey = coseRsaKey((RSAPublicKey) pair.getPublic());
        } else {
            KeyPairGenerator gen = KeyPairGenerator.getInstance("EC");
            gen.initialize(new ECGenParameterSpec("secp256r1"),
                    new SecureRandom());
            pair = gen.generateKeyPair();
            coseKey = coseEcKey((ECPublicKey) pair.getPublic());
        }
        PrivateKey priv = pair.getPrivate();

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
        // UP + UV + BE + BS + AT: the shared store is synced
        // between the module and provider routes.
        authData.write(0x5d);
        authData.write(new byte[]{0, 0, 0, 0}); // sign count
        authData.write(new byte[16]); // aaguid
        authData.write((credId.length >> 8) & 0xff);
        authData.write(credId.length & 0xff);
        authData.write(credId);
        authData.write(coseKey);

        ByteArrayOutputStream attObj = new ByteArrayOutputStream();
        attObj.write(0xa3);
        writeText(attObj, "fmt");
        writeText(attObj, "none");
        writeText(attObj, "attStmt");
        attObj.write(0xa0);
        writeText(attObj, "authData");
        writeBytes(attObj, authData.toByteArray());

        JSONObject entry = new JSONObject();
        entry.put("credId", b64(credId));
        entry.put("rpId", rpId);
        entry.put("rpName", rp == null ? rpId
                : rp.optString("name", rpId));
        entry.put("userHandle", userHandle);
        entry.put("userName", userName);
        entry.put("displayName", displayName);
        entry.put("privateKey", b64(priv.getEncoded()));
        entry.put("alg", alg);
        entry.put("discoverable", discoverable);
        entry.put("userVerification", userVerification);
        entry.put("signCount", 0);
        byte[] prfSecret = new byte[32];
        new SecureRandom().nextBytes(prfSecret);
        entry.put("prfSecret", b64(prfSecret));
        entry.put("createdAt", System.currentTimeMillis());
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
        JSONObject ext = extensionResults(options, discoverable);
        if (ext.length() > 0) out.put("clientExtensionResults", ext);
        return out.toString();
    }

    private static int chooseAlg(JSONObject options) {
        JSONArray params = options.optJSONArray("pubKeyCredParams");
        if (params == null || params.length() == 0) return -7;
        boolean rsa = false;
        for (int i = 0; i < params.length(); i++) {
            JSONObject p = params.optJSONObject(i);
            if (p == null) continue;
            int alg = p.optInt("alg", 0);
            if (alg == -7) return -7;
            if (alg == -257) rsa = true;
        }
        if (rsa) return -257;
        throw new IllegalArgumentException(
                "no supported pubKeyCredParams");
    }

    private static JSONObject extensionResults(JSONObject options,
                                               boolean discoverable)
            throws Exception {
        JSONObject out = new JSONObject();
        JSONObject ext = options.optJSONObject("extensions");
        if (ext == null) return out;
        if (ext.has("credProps")) {
            out.put("credProps",
                    new JSONObject().put("rk", discoverable));
        }
        if (ext.has("largeBlob")) {
            out.put("largeBlob",
                    new JSONObject().put("supported", true));
        }
        if (ext.has("prf")) {
            out.put("prf", new JSONObject().put("enabled", true));
        }
        return out;
    }

    /** Builds an assertion response JSON, or null when no entry fits. */
    static String assertEntry(Context ctx, JSONObject options,
                              String origin) throws Exception {
        return assertEntry(ctx, options, origin, null);
    }

    static String assertEntry(Context ctx, JSONObject options,
                              String origin, String preferredCredId)
            throws Exception {
        String challenge = options.optString("challenge", "");
        if (challenge.isEmpty()) {
            throw new IllegalArgumentException("challenge missing");
        }
        String rpId = options.optString("rpId", "");
        JSONArray allow = options.optJSONArray("allowCredentials");
        JSONArray entries = loadEntries(ctx);
        JSONObject chosen = null;
        // Newest matching entry wins; an explicit preference from
        // the provider picker wins over recency.
        for (int i = entries.length() - 1; i >= 0; i--) {
            JSONObject e = entries.getJSONObject(i);
            if (!matches(e, rpId, allow)) continue;
            if (preferredCredId != null
                    && !preferredCredId.equals(e.optString("credId"))) {
                continue;
            }
            chosen = e;
            break;
        }
        if (chosen == null) return null;
        if (rpId.isEmpty()) rpId = chosen.optString("rpId");

        JSONObject clientData = new JSONObject();
        clientData.put("type", "webauthn.get");
        clientData.put("challenge", challenge);
        clientData.put("origin", origin);
        clientData.put("crossOrigin", false);
        byte[] clientDataBytes = clientData.toString()
                .getBytes(StandardCharsets.UTF_8);

        int count = chosen.optInt("signCount", 0) + 1;
        chosen.put("signCount", count);
        chosen.put("lastUsedAt", System.currentTimeMillis());
        saveEntries(ctx, entries);

        ByteArrayOutputStream authData = new ByteArrayOutputStream();
        authData.write(sha256(rpId.getBytes(StandardCharsets.UTF_8)));
        authData.write(0x1d); // UP + UV + BE + BS
        authData.write((count >> 24) & 0xff);
        authData.write((count >> 16) & 0xff);
        authData.write((count >> 8) & 0xff);
        authData.write(count & 0xff);
        byte[] authDataBytes = authData.toByteArray();

        int alg = chosen.optInt("alg", -7);
        PrivateKey priv = KeyFactory
                .getInstance(alg == -257 ? "RSA" : "EC")
                .generatePrivate(new PKCS8EncodedKeySpec(
                        unb64(chosen.getString("privateKey"))));
        Signature sig = Signature.getInstance(
                alg == -257 ? "SHA256withRSA" : "SHA256withECDSA");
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
        JSONObject ext = extensionResults(options, true);
        if (ext.length() > 0) out.put("clientExtensionResults", ext);
        JSONObject extOut = assertionExtensions(ctx, entries,
                chosen, options);
        if (extOut.length() > 0) {
            out.put("clientExtensionResults", extOut);
        }
        return out.toString();
    }

    private static byte[] coseEcKey(ECPublicKey pub) throws Exception {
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

    private static byte[] coseRsaKey(RSAPublicKey pub) throws Exception {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        out.write(0xa4);
        writeInt(out, 1);
        writeInt(out, 3); // RSA
        writeInt(out, 3);
        writeInt(out, -257); // RS256
        writeInt(out, -1);
        writeBytes(out, unsigned(pub.getModulus()));
        writeInt(out, -2);
        writeBytes(out, unsigned(pub.getPublicExponent()));
        return out.toByteArray();
    }

    private static byte[] unsigned(BigInteger value) {
        byte[] raw = value.toByteArray();
        if (raw.length > 1 && raw[0] == 0) {
            byte[] trimmed = new byte[raw.length - 1];
            System.arraycopy(raw, 1, trimmed, 0, trimmed.length);
            return trimmed;
        }
        return raw;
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
        } else if (value < 65536) {
            out.write(mt | 25);
            out.write((value >> 8) & 0xff);
            out.write(value & 0xff);
        } else {
            out.write(mt | 26);
            out.write((value >> 24) & 0xff);
            out.write((value >> 16) & 0xff);
            out.write((value >> 8) & 0xff);
            out.write(value & 0xff);
        }
    }

    private static JSONObject assertionExtensions(Context ctx,
            JSONArray entries, JSONObject chosen, JSONObject options)
            throws Exception {
        JSONObject out = new JSONObject();
        JSONObject ext = options.optJSONObject("extensions");
        if (ext == null) return out;
        JSONObject prf = ext.optJSONObject("prf");
        if (prf != null) {
            JSONObject eval = prf.optJSONObject("eval");
            String secret = chosen.optString("prfSecret", "");
            if (eval != null && !secret.isEmpty()) {
                JSONObject results = new JSONObject();
                if (eval.has("first")) {
                    results.put("first", b64(prfOutput(secret,
                            unb64(eval.optString("first")))));
                }
                if (eval.has("second")) {
                    results.put("second", b64(prfOutput(secret,
                            unb64(eval.optString("second")))));
                }
                if (results.length() > 0) {
                    out.put("prf", new JSONObject()
                            .put("results", results));
                }
            }
        }
        JSONObject largeBlob = ext.optJSONObject("largeBlob");
        if (largeBlob != null) {
            JSONObject lb = new JSONObject();
            if (largeBlob.has("write")) {
                chosen.put("largeBlob",
                        largeBlob.optString("write"));
                saveEntries(ctx, entries);
                lb.put("written", true);
            }
            if (largeBlob.optBoolean("read", false)) {
                String blob = chosen.optString("largeBlob", "");
                if (!blob.isEmpty()) lb.put("blob", blob);
            }
            if (lb.length() > 0) out.put("largeBlob", lb);
        }
        return out;
    }

    private static byte[] prfOutput(String secretB64, byte[] salt)
            throws Exception {
        ByteArrayOutputStream data = new ByteArrayOutputStream();
        data.write("WebAuthn PRF".getBytes(StandardCharsets.UTF_8));
        data.write(0);
        data.write(salt);
        javax.crypto.Mac mac =
                javax.crypto.Mac.getInstance("HmacSHA256");
        mac.init(new javax.crypto.spec.SecretKeySpec(
                unb64(secretB64), "HmacSHA256"));
        return mac.doFinal(sha256(data.toByteArray()));
    }
}
