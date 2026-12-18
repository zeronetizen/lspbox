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

    public static class Spi extends KeyStoreSpi {
        @Override
        public Key engineGetKey(String alias, char[] password) {
            KeyPair pair = ENTRIES.get(alias);
            MainHook.log("vault getKey " + alias + " -> "
                    + (pair != null));
            return pair == null ? null : pair.getPrivate();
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
            ENTRIES.remove(alias);
            MainHook.log("vault deleteEntry " + alias);
        }

        @Override
        public Enumeration<String> engineAliases() {
            return java.util.Collections.enumeration(
                    ENTRIES.keySet());
        }

        @Override
        public boolean engineContainsAlias(String alias) {
            boolean has = ENTRIES.containsKey(alias);
            MainHook.log("vault containsAlias " + alias
                    + "=" + has);
            return has;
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
                java.security.KeyPairGenerator gen =
                        java.security.KeyPairGenerator
                                .getInstance(algorithm);
                if ("EC".equals(algorithm)) {
                    gen.initialize(
                            new java.security.spec.ECGenParameterSpec(
                                    "secp256r1"));
                } else {
                    gen.initialize(2048);
                }
                KeyPair pair = gen.generateKeyPair();
                if (alias != null) {
                    ENTRIES.put(alias, pair);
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
