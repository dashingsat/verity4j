package io.verity4j.core.invokerfixtures;

/** Public factory exposing an instance of the package-private {@link HiddenPrivateSpec} to other packages. */
public final class HiddenPrivateSpecFactory {

    private HiddenPrivateSpecFactory() {}

    public static Object create() {
        return new HiddenPrivateSpec();
    }
}
