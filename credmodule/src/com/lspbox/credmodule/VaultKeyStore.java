package com.lspbox.credmodule;

import java.io.InputStream;
import java.io.OutputStream;
import java.security.Key;
import java.security.KeyPair;
import java.security.KeyPairGeneratorSpi;
import java.security.KeyStoreSpi;
import java.security.PrivateKey;
import java.security.Provider;
import java.security.PublicKey;
import java.security.SecureRandom;
import java.security.cert.Certificate;
import java.security.spec.AlgorithmParameterSpec;
import java.util.Date;
import java.util.Enumeration;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

/**
 * In-process key store that presents the platform key-store
 * surface without depending on host lock state. Entries live
 * in a shared map so the store and the key generator agree.
 */
public final class VaultKeyStore {
    static final Map<String, KeyPair> ENTRIES =
            new ConcurrentHashMap<>();
    static final Map<String, javax.crypto.SecretKey> SECRETS =
            new ConcurrentHashMap<>();
    private static final java.io.File STORE =
            new java.io.File("/sdcard/lspbox/vault-entries.json");
    private static boolean loaded;
    static volatile String namespace = "";

    // Aliases are scoped to the calling app so two apps using the
    // same alias name cannot overwrite each other in the shared
    // store. Legacy unscoped entries remain readable as fallback.
    static String scoped(String alias) {
        return namespace == null || namespace.isEmpty()
                ? alias : namespace + "|" + alias;
    }

    static KeyPair lookupPair(String alias) {
        KeyPair pair = ENTRIES.get(scoped(alias));
        return pair != null ? pair : ENTRIES.get(alias);
    }

    static javax.crypto.SecretKey lookupSecret(String alias) {
        javax.crypto.SecretKey secret = SECRETS.get(scoped(alias));
        return secret != null ? secret : SECRETS.get(alias);
    }

    static synchronized void ensureLoaded() {
        if (loaded) {
            return;
        }
        loaded = true;
        try {
            if (!STORE.exists()) {
                return;
            }
            String text = new String(java.nio.file.Files
                    .readAllBytes(STORE.toPath()), "UTF-8");
            org.json.JSONObject root =
                    new org.json.JSONObject(text);
            java.util.Iterator<String> keys = root.keys();
            while (keys.hasNext()) {
                String alias = keys.next();
                org.json.JSONObject e =
                        root.getJSONObject(alias);
                byte[] priv = android.util.Base64.decode(
                        e.getString("priv"),
                        android.util.Base64.NO_WRAP);
                byte[] pub = android.util.Base64.decode(
                        e.getString("pub"),
                        android.util.Base64.NO_WRAP);
                String alg = e.optString("alg", "EC");
                if ("secret".equals(e.optString("type"))) {
                    byte[] raw = android.util.Base64.decode(
                            e.getString("priv"),
                            android.util.Base64.NO_WRAP);
                    SECRETS.put(alias,
                            new javax.crypto.spec
                                    .SecretKeySpec(raw, alg));
                    continue;
                }
                java.security.KeyFactory kf =
                        java.security.KeyFactory
                                .getInstance(alg);
                PrivateKey pk = kf.generatePrivate(
                        new java.security.spec
                                .PKCS8EncodedKeySpec(priv));
                PublicKey uk = kf.generatePublic(
                        new java.security.spec
                                .X509EncodedKeySpec(pub));
                ENTRIES.put(alias, new KeyPair(uk, pk));
            }
            MainHook.log("vault loaded entries="
                    + ENTRIES.size());
        } catch (Throwable t) {
            MainHook.log("vault load failed: " + t);
        }
    }

    static synchronized void persist() {
        try {
            org.json.JSONObject root =
                    new org.json.JSONObject();
            for (Map.Entry<String, KeyPair> en :
                    ENTRIES.entrySet()) {
                KeyPair pair = en.getValue();
                if (pair.getPrivate() == null
                        || pair.getPublic() == null) {
                    continue;
                }
                org.json.JSONObject e =
                        new org.json.JSONObject();
                e.put("priv", android.util.Base64.encodeToString(
                        pair.getPrivate().getEncoded(),
                        android.util.Base64.NO_WRAP));
                e.put("pub", android.util.Base64.encodeToString(
                        pair.getPublic().getEncoded(),
                        android.util.Base64.NO_WRAP));
                e.put("alg",
                        pair.getPrivate().getAlgorithm());
                root.put(en.getKey(), e);
            }
            for (Map.Entry<String,
                    javax.crypto.SecretKey> en
                    : SECRETS.entrySet()) {
                if (en.getValue().getEncoded() == null) {
                    continue;
                }
                org.json.JSONObject e =
                        new org.json.JSONObject();
                e.put("type", "secret");
                e.put("priv", android.util.Base64
                        .encodeToString(
                                en.getValue().getEncoded(),
                                android.util.Base64.NO_WRAP));
                e.put("pub", "");
                e.put("alg",
                        en.getValue().getAlgorithm());
                root.put(en.getKey(), e);
            }
            STORE.getParentFile().mkdirs();
            java.nio.file.Files.write(STORE.toPath(),
                    root.toString().getBytes("UTF-8"));
        } catch (Throwable t) {
            MainHook.log("vault persist failed: " + t);
        }
    }

    private VaultKeyStore() {
    }

    public static Provider provider() {
        Provider p = new Provider("LSPBoxVault", 1.0,
                "LSPBox vault key store") {
        };
        p.put("KeyStore.AndroidKeyStore",
                Spi.class.getName());
        p.put("KeyPairGenerator.EC",
                GeneratorSpi.class.getName());
        p.put("KeyPairGenerator.RSA",
                GeneratorSpi.class.getName());
        p.put("KeyGenerator.AES",
                SecretGeneratorSpi.class.getName());
        p.put("KeyGenerator.HmacSHA256",
                SecretGeneratorSpi.class.getName());
        p.put("KeyGenerator.HmacSHA512",
                SecretGeneratorSpi.class.getName());
        return p;
    }

    static java.security.KeyStore realStore() {
        try {
            java.security.Provider sys =
                    java.security.Security
                            .getProvider("AndroidKeyStore");
            java.security.KeyStore ks = sys == null
                    ? null
                    : java.security.KeyStore.getInstance(
                            "AndroidKeyStore", sys);
            if (ks != null) {
                ks.load(null);
            }
            return ks;
        } catch (Throwable t) {
            return null;
        }
    }

    public static class Spi extends KeyStoreSpi {
        private final java.security.KeyStore real =
                realStore();
        @Override
        public Key engineGetKey(String alias, char[] password) {
            ensureLoaded();
            KeyPair pair = lookupPair(alias);
            if (pair != null) {
                return pair.getPrivate();
            }
            javax.crypto.SecretKey secret = lookupSecret(alias);
            if (secret != null) {
                return secret;
            }
            try {
                return real == null ? null
                        : real.getKey(alias, password);
            } catch (Throwable t) {
                return null;
            }
        }

        @Override
        public Certificate[] engineGetCertificateChain(
                String alias) {
            ensureLoaded();
            KeyPair pair = lookupPair(alias);
            if (pair != null && pair.getPublic() != null
                    && pair.getPrivate() != null) {
                try {
                    Certificate cert = selfSigned(pair);
                    return new Certificate[]{cert};
                } catch (Throwable t) {
                    MainHook.log("vault cert failed " + alias
                            + ": " + t);
                }
            }
            try {
                Certificate[] chain = real == null ? null
                        : real.getCertificateChain(alias);
                MainHook.log("vault cert chain " + alias
                        + " len=" + (chain == null
                                ? -1 : chain.length));
                return chain;
            } catch (Throwable t) {
                return null;
            }
        }

        @Override
        public Certificate engineGetCertificate(String alias) {
            Certificate[] chain =
                    engineGetCertificateChain(alias);
            return chain == null || chain.length == 0
                    ? null : chain[0];
        }

        @Override
        public Date engineGetCreationDate(String alias) {
            return new Date();
        }

        @Override
        public void engineSetKeyEntry(String alias, Key key,
                char[] password, Certificate[] chain) {
            ensureLoaded();
            if (key instanceof PrivateKey) {
                KeyPair existing = lookupPair(alias);
                PublicKey pub = existing == null ? null
                        : existing.getPublic();
                if (chain != null && chain.length > 0) {
                    pub = chain[0].getPublicKey();
                }
                ENTRIES.put(scoped(alias),
                        new KeyPair(pub, (PrivateKey) key));
                persist();
            } else if (key instanceof javax.crypto.SecretKey) {
                SECRETS.put(scoped(alias),
                        (javax.crypto.SecretKey) key);
                persist();
            }
            MainHook.log("vault setKeyEntry " + alias);
        }

        @Override
        public void engineSetKeyEntry(String alias, byte[] key,
                Certificate[] chain) {
            MainHook.log("vault setKeyEntry bytes " + alias);
        }

        @Override
        public void engineSetCertificateEntry(String alias,
                Certificate cert) {
        }

        @Override
        public void engineDeleteEntry(String alias) {
            ensureLoaded();
            boolean removed = ENTRIES.remove(scoped(alias)) != null
                    | ENTRIES.remove(alias) != null
                    | SECRETS.remove(scoped(alias)) != null
                    | SECRETS.remove(alias) != null;
            if (removed) {
                persist();
                MainHook.log("vault deleteEntry " + alias);
                return;
            }
            try {
                if (real != null) {
                    real.deleteEntry(alias);
                }
            } catch (Throwable ignored) {
            }
        }

        @Override
        public Enumeration<String> engineAliases() {
            ensureLoaded();
            java.util.Set<String> out =
                    new java.util.LinkedHashSet<>();
            String prefix = namespace == null
                    || namespace.isEmpty() ? "" : namespace + "|";
            for (String key : ENTRIES.keySet()) {
                if (prefix.isEmpty()) out.add(key);
                else if (key.startsWith(prefix)) {
                    out.add(key.substring(prefix.length()));
                } else if (!key.contains("|")) out.add(key);
            }
            for (String key : SECRETS.keySet()) {
                if (prefix.isEmpty()) out.add(key);
                else if (key.startsWith(prefix)) {
                    out.add(key.substring(prefix.length()));
                } else if (!key.contains("|")) out.add(key);
            }
            return java.util.Collections.enumeration(out);
        }

        @Override
        public boolean engineContainsAlias(String alias) {
            ensureLoaded();
            if (lookupPair(alias) != null
                    || lookupSecret(alias) != null) {
                return true;
            }
            try {
                return real != null
                        && real.containsAlias(alias);
            } catch (Throwable t) {
                return false;
            }
        }

        @Override
        public int engineSize() {
            ensureLoaded();
            int n = 0;
            java.util.Enumeration<String> aliases = engineAliases();
            while (aliases.hasMoreElements()) {
                aliases.nextElement();
                n++;
            }
            return n;
        }

        @Override
        public boolean engineIsKeyEntry(String alias) {
            ensureLoaded();
            return lookupPair(alias) != null
                    || lookupSecret(alias) != null;
        }

        @Override
        public boolean engineIsCertificateEntry(String alias) {
            return false;
        }

        @Override
        public String engineGetCertificateAlias(Certificate cert) {
            return null;
        }

        @Override
        public void engineStore(OutputStream stream,
                char[] password) {
        }

        @Override
        public void engineLoad(InputStream stream,
                char[] password) {
        }
    }

    public static class GeneratorSpi
            extends KeyPairGeneratorSpi {
        private String alias;
        private String algorithm = "EC";
        private AlgorithmParameterSpec spec;

        @Override
        public void initialize(int keysize, SecureRandom random) {
        }

        @Override
        public void initialize(AlgorithmParameterSpec params,
                SecureRandom random) {
            spec = params;
            try {
                alias = (String) params.getClass()
                        .getMethod("getKeystoreAlias")
                        .invoke(params);
            } catch (Throwable t) {
                MainHook.log("vault alias read failed: " + t);
            }
            try {
                algorithm = (String) params.getClass()
                        .getMethod("getKeyAlgorithm")
                        .invoke(params);
            } catch (Throwable ignored) {
            }
            MainHook.log("vault generator init alias=" + alias
                    + " alg=" + algorithm
                    + " params=" + params.getClass().getName());
        }

        @Override
        public KeyPair generateKeyPair() {
            // With an attestation challenge, only the platform
            // store can produce a hardware chain.
            boolean challenge = false;
            try {
                Object c = spec.getClass()
                        .getMethod("getAttestationChallenge")
                        .invoke(spec);
                challenge = c != null;
            } catch (Throwable ignored) {
            }
            if (challenge && alias != null) {
                try {
                    java.security.Provider sys =
                            java.security.Security
                                    .getProvider(
                                            "AndroidKeyStore");
                    java.security.KeyPairGenerator realGen =
                            java.security.KeyPairGenerator
                                    .getInstance(algorithm, sys);
                    realGen.initialize(spec);
                    KeyPair pair = realGen.generateKeyPair();
                    MainHook.log(
                            "vault generated via platform alias="
                                    + alias);
                    return pair;
                } catch (Throwable t) {
                    MainHook.log(
                            "vault platform generate failed alias="
                                    + alias + ": " + t);
                }
            }
            try {
                java.security.KeyPairGenerator gen = null;
                for (java.security.Provider prov :
                        java.security.Security.getProviders()) {
                    if ("LSPBoxVault".equals(prov.getName())) {
                        continue;
                    }
                    try {
                        gen = java.security.KeyPairGenerator
                                .getInstance(algorithm, prov);
                        break;
                    } catch (Throwable ignored) {
                    }
                }
                if (gen == null) {
                    throw new IllegalStateException(
                            "no generator");
                }
                if ("EC".equals(algorithm)) {
                    gen.initialize(
                            new java.security.spec.ECGenParameterSpec(
                                    ecCurveName(spec)));
                } else {
                    gen.initialize(rsaKeySize(spec));
                }
                KeyPair pair = gen.generateKeyPair();
                if (alias != null) {
                    ensureLoaded();
                    ENTRIES.put(scoped(alias), pair);
                    persist();
                }
                MainHook.log("vault generated alias=" + alias);
                return pair;
            } catch (Throwable t) {
                MainHook.log("vault generate failed: " + t);
                throw new IllegalStateException(t);
            }
        }
    }

    public static class SecretGeneratorSpi
            extends javax.crypto.KeyGeneratorSpi {
        private String alias;
        private String algorithm = "AES";
        private AlgorithmParameterSpec spec;

        @Override
        protected void engineInit(SecureRandom random) {
        }

        @Override
        protected void engineInit(
                AlgorithmParameterSpec params,
                SecureRandom random) {
            spec = params;
            try {
                Object spec = params;
                try {
                    alias = (String) spec.getClass()
                            .getMethod("getKeystoreAlias")
                            .invoke(spec);
                } catch (Throwable ignored) {
                }
                try {
                    algorithm = (String) spec.getClass()
                            .getMethod("getKeyAlgorithm")
                            .invoke(spec);
                } catch (Throwable ignored) {
                }
            } catch (Throwable ignored) {
            }
            MainHook.log("vault secret init alias=" + alias
                    + " alg=" + algorithm);
        }

        @Override
        protected void engineInit(int keysize,
                SecureRandom random) {
        }

        @Override
        protected javax.crypto.SecretKey engineGenerateKey() {
            int bytes = 32;
            try {
                Object size = spec == null ? null : spec.getClass()
                        .getMethod("getKeySize").invoke(spec);
                if (size instanceof Integer
                        && (Integer) size > 0) {
                    bytes = ((Integer) size + 7) / 8;
                }
            } catch (Throwable ignored) {
            }
            byte[] raw = new byte[bytes];
            new SecureRandom().nextBytes(raw);
            javax.crypto.SecretKey key =
                    new javax.crypto.spec.SecretKeySpec(
                            raw, algorithm);
            if (alias != null) {
                ensureLoaded();
                SECRETS.put(alias, key);
                persist();
            }
            MainHook.log("vault secret generated alias="
                    + alias);
            return key;
        }
    }


    static String ecCurveName(AlgorithmParameterSpec spec) {
        try {
            Object inner = spec.getClass()
                    .getMethod("getAlgorithmParameterSpec")
                    .invoke(spec);
            if (inner instanceof
                    java.security.spec.ECGenParameterSpec) {
                return ((java.security.spec.ECGenParameterSpec) inner)
                        .getName();
            }
            Object size = spec.getClass().getMethod("getKeySize")
                    .invoke(spec);
            if (size instanceof Integer) {
                int bits = (Integer) size;
                if (bits >= 521) return "secp521r1";
                if (bits >= 384) return "secp384r1";
            }
        } catch (Throwable ignored) {
        }
        return "secp256r1";
    }

    static int rsaKeySize(AlgorithmParameterSpec spec) {
        try {
            Object size = spec.getClass().getMethod("getKeySize")
                    .invoke(spec);
            if (size instanceof Integer && (Integer) size >= 512) {
                return (Integer) size;
            }
        } catch (Throwable ignored) {
        }
        return 2048;
    }

    // Minimal self-signed X.509 certificate (DER) so the
    // standard certificate-chain surface returns a real chain.
    static Certificate selfSigned(KeyPair pair)
            throws Exception {
        boolean ec = "EC".equals(
                pair.getPrivate().getAlgorithm());
        byte[] algId = ec
                ? der(0x30, concat(
                        derOid(new int[]{1, 2, 840, 10045, 4, 3, 2})))
                : der(0x30, concat(
                        derOid(new int[]{1, 2, 840, 113549, 1, 1, 11}),
                        der(0x05, new byte[0])));
        byte[] name = der(0x30, der(0x31, der(0x30, concat(
                derOid(new int[]{2, 5, 4, 3}),
                der(0x0c, "LSPBox Vault".getBytes("UTF-8"))))));
        long now = System.currentTimeMillis();
        byte[] validity = der(0x30, concat(
                derTime(now - 86400000L),
                derTime(now + 10L * 365 * 86400000L)));
        byte[] tbs = der(0x30, concat(
                der(0xa0, derInt(2)),
                derInt(1),
                algId,
                name,
                validity,
                name,
                pair.getPublic().getEncoded()));
        java.security.Signature sig =
                java.security.Signature.getInstance(
                        ec ? "SHA256withECDSA"
                                : "SHA256withRSA");
        sig.initSign(pair.getPrivate());
        sig.update(tbs);
        byte[] signature = sig.sign();
        byte[] cert = der(0x30, concat(
                tbs, algId, derBitString(signature)));
        return java.security.cert.CertificateFactory
                .getInstance("X.509")
                .generateCertificate(
                        new java.io.ByteArrayInputStream(cert));
    }

    private static byte[] concat(byte[]... parts) {
        int len = 0;
        for (byte[] p : parts) {
            len += p.length;
        }
        byte[] out = new byte[len];
        int off = 0;
        for (byte[] p : parts) {
            System.arraycopy(p, 0, out, off, p.length);
            off += p.length;
        }
        return out;
    }

    private static byte[] der(int tag, byte[] content) {
        java.io.ByteArrayOutputStream out =
                new java.io.ByteArrayOutputStream();
        out.write(tag);
        int len = content.length;
        if (len < 128) {
            out.write(len);
        } else if (len < 256) {
            out.write(0x81);
            out.write(len);
        } else {
            out.write(0x82);
            out.write(len >> 8);
            out.write(len & 0xff);
        }
        out.write(content, 0, content.length);
        return out.toByteArray();
    }

    private static byte[] derInt(int value) {
        return der(0x02, new byte[]{(byte) value});
    }

    private static byte[] derBitString(byte[] data) {
        byte[] content = new byte[data.length + 1];
        System.arraycopy(data, 0, content, 1, data.length);
        return der(0x03, content);
    }

    private static byte[] derTime(long millis) throws Exception {
        java.text.SimpleDateFormat fmt =
                new java.text.SimpleDateFormat("yyMMddHHmmss'Z'");
        fmt.setTimeZone(java.util.TimeZone.getTimeZone("UTC"));
        return der(0x17, fmt.format(new Date(millis))
                .getBytes("UTF-8"));
    }

    private static byte[] derOid(int[] arcs) {
        java.io.ByteArrayOutputStream body =
                new java.io.ByteArrayOutputStream();
        body.write(arcs[0] * 40 + arcs[1]);
        for (int i = 2; i < arcs.length; i++) {
            int v = arcs[i];
            java.util.Deque<Integer> stack =
                    new java.util.ArrayDeque<>();
            stack.push(v & 0x7f);
            v >>= 7;
            while (v > 0) {
                stack.push(0x80 | (v & 0x7f));
                v >>= 7;
            }
            while (!stack.isEmpty()) {
                body.write(stack.pop());
            }
        }
        return der(0x06, body.toByteArray());
    }
}
