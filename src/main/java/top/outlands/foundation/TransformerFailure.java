package top.outlands.foundation;

/**
 * What a transformer threw, named after whoever registered it.
 *
 * <p>Thrown in place of the transformer's own throwable, which it carries as its cause, when a
 * {@link TransformerInfoProvider} could name the transformer. A transformer nobody can name fails as it always did.
 */
public final class TransformerFailure extends RuntimeException {

    private static final long serialVersionUID = 1L;

    private final String info;

    public TransformerFailure(Object transformer, String info, String transformedName, Throwable cause) {
        super("Exception in class transformer " + transformer + " from " + info + " while transforming " + transformedName, cause);
        this.info = info;
    }

    /**
     * @return what the provider said about the transformer
     */
    public String info() {
        return this.info;
    }
}
