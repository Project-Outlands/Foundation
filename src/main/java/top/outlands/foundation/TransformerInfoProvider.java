package top.outlands.foundation;

import net.minecraft.launchwrapper.IClassTransformer;

/**
 * Says who a transformer belongs to, for the report of its failure.
 *
 * <p>A provider is asked only when a transformer throws, so an answer may cost anything: looking the transformer's
 * class up on the class path, reading a registry. The latest registration is asked first, and the first answer wins;
 * {@code null} means this provider does not know the transformer.
 */
public interface TransformerInfoProvider {

    /**
     * @param transformer the transformer that failed
     * @return what to blame for it, or {@code null} when this provider does not know it
     */
    default String describe(IClassTransformer transformer) {
        return null;
    }

    /**
     * @param transformer the transformer that failed
     * @return what to blame for it, or {@code null} when this provider does not know it
     */
    default String describe(IExplicitTransformer transformer) {
        return null;
    }
}
