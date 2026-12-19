package java.lang;

// Compile-time stub only; never packaged. Declares the hidden
// Runtime.nativeLoad so the metaloader source compiles against
// the signature it looks up reflectively at runtime.
public class Runtime {
    public static Runtime getRuntime() {
        throw new UnsupportedOperationException();
    }

    public String nativeLoad(String filename, ClassLoader loader) {
        throw new UnsupportedOperationException();
    }
}
