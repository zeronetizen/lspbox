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
    private static final java.io.File STORE =
            new java.io.File("/sdcard/lspbox/vault-entries.json");
    private static boolean loaded;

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
            KeyPair pair = ENTRIES.get(alias);
            if (pair != null) {
                return pair.getPrivate();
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
            return null;
        }

        @Override
        public Certificate engineGetCertificate(String alias) {
            return null;
        }

        @Override
        public Date engineGetCreationDate(String alias) {
            return new Date();
        }

        @Override
        public void engineSetKeyEntry(String alias, Key key,
                char[] password, Certificate[] chain) {
            PublicKey pub = null;
            if (key instanceof PrivateKey) {
                ENTRIES.put(alias,
                        new KeyPair(pub, (PrivateKey) key));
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
            if (ENTRIES.remove(alias) != null) {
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
            return java.util.Collections.enumeration(
                    ENTRIES.keySet());
        }

        @Override
        public boolean engineContainsAlias(String alias) {
            ensureLoaded();
            if (ENTRIES.containsKey(alias)) {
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
            return ENTRIES.size();
        }

        @Override
        public boolean engineIsKeyEntry(String alias) {
            return ENTRIES.containsKey(alias);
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

        @Override
        public void initialize(int keysize, SecureRandom random) {
        }

        @Override
        public void initialize(AlgorithmParameterSpec params,
                SecureRandom random) {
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
            MainHook.log("vault generator init alias=" + alias
                    + " alg=" + algorithm);
        }

        @Override
        public KeyPair generateKeyPair() {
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
                                    "secp256r1"));
                } else {
                    gen.initialize(2048);
                }
                KeyPair pair = gen.generateKeyPair();
                if (alias != null) {
                    ensureLoaded();
                    ENTRIES.put(alias, pair);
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
}
