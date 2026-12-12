package top.outlands.foundation;

import net.minecraft.launchwrapper.IClassTransformer;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import top.outlands.foundation.boot.TransformerHolder;

import java.io.IOException;
import java.util.List;
import java.util.Map;
import java.util.PriorityQueue;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * A transformer that fails is named after whoever registered it; one nobody can name fails as it always did.
 *
 * <p>The providers a test registers stay registered for the rest of the JVM - there is no way back - so each one
 * answers for its own transformer instances only and never for another test's.
 */
class TransformerFailureTest {

    private static final byte[] BYTES = {1, 2, 3};

    private final TransformerHolder holder = new TransformerHolder();
    private List<IClassTransformer> previousTransformers;
    private Map<String, PriorityQueue<IExplicitTransformer>> previousExplicit;

    @BeforeEach
    void fillTheHolder() {
        this.previousTransformers = TransformerHolder.transformers;
        this.previousExplicit = TransformerHolder.explicitTransformers;
        TransformerDelegate.fillTransformerHolder(holder);
    }

    @AfterEach
    void restoreTheHolder() {
        TransformerHolder.transformers = this.previousTransformers;
        TransformerHolder.explicitTransformers = this.previousExplicit;
    }

    @Test
    void aNamedTransformerFailsAsATransformerFailure() {
        Throwing failing = new Throwing();
        Throwing after = new Throwing();
        TransformerDelegate.registerTransformer(failing);
        TransformerDelegate.registerTransformer(after);
        TransformerDelegate.registerInfoProvider(naming(failing, "coremod examplemod"));

        TransformerFailure failure = assertThrows(TransformerFailure.class,
                () -> holder.runTransformersFunction.apply("a.Name", "b.Name", BYTES));

        assertEquals("coremod examplemod", failure.info());
        assertSame(Throwing.FAILURE, failure.getCause(), "the transformer is still the one that failed");
        assertTrue(failure.getMessage().contains("coremod examplemod"), failure.getMessage());
        assertTrue(failure.getMessage().contains("b.Name"), failure.getMessage());
        assertFalse(after.called, "the chain stops at the transformer that failed");
    }

    @Test
    void aTransformerNobodyCanNameFailsAsItself() {
        TransformerDelegate.registerTransformer(new Throwing());

        IllegalStateException thrown = assertThrows(IllegalStateException.class,
                () -> holder.runTransformersFunction.apply("a.Name", "b.Name", BYTES));

        assertSame(Throwing.FAILURE, thrown);
    }

    @Test
    void aCheckedThrowableNobodyCanNameIsNotWrapped() {
        TransformerDelegate.registerTransformer(new ThrowingChecked());

        IOException thrown = assertThrows(IOException.class,
                () -> holder.runTransformersFunction.apply("a.Name", "b.Name", BYTES));

        assertSame(ThrowingChecked.FAILURE, thrown);
    }

    @Test
    void aNamedExplicitTransformerFailsAsATransformerFailure() {
        ThrowingExplicit failing = new ThrowingExplicit();
        TransformerDelegate.registerExplicitTransformer(failing, "b.Name");
        TransformerDelegate.registerInfoProvider(new TransformerInfoProvider() {
            @Override
            public String describe(IExplicitTransformer candidate) {
                return candidate == failing ? "mod example" : null;
            }
        });

        TransformerFailure failure = assertThrows(TransformerFailure.class,
                () -> holder.runExplicitTransformersFunction.apply("b.Name", BYTES));

        assertEquals("mod example", failure.info());
        assertSame(ThrowingExplicit.FAILURE, failure.getCause());
    }

    @Test
    void anExplicitTransformerNobodyCanNameFailsAsItself() {
        TransformerDelegate.registerExplicitTransformer(new ThrowingExplicit(), "b.Name");

        IllegalStateException thrown = assertThrows(IllegalStateException.class,
                () -> holder.runExplicitTransformersFunction.apply("b.Name", BYTES));

        assertSame(ThrowingExplicit.FAILURE, thrown);
    }

    @Test
    void theLatestProviderIsAskedFirst() {
        Throwing failing = new Throwing();
        TransformerDelegate.registerTransformer(failing);
        TransformerDelegate.registerInfoProvider(naming(failing, "first"));
        TransformerDelegate.registerInfoProvider(naming(failing, "second"));

        TransformerFailure failure = assertThrows(TransformerFailure.class,
                () -> holder.runTransformersFunction.apply("a.Name", "b.Name", BYTES));

        assertEquals("second", failure.info());
    }

    @Test
    void describeAnswersNullWhenNoProviderKnowsTheTransformer() {
        assertNull(TransformerDelegate.describe(new Throwing()));
        assertNull(TransformerDelegate.describe(new ThrowingExplicit()));
    }

    private static TransformerInfoProvider naming(IClassTransformer transformer, String info) {
        return new TransformerInfoProvider() {
            @Override
            public String describe(IClassTransformer candidate) {
                return candidate == transformer ? info : null;
            }
        };
    }

    static final class Throwing implements IClassTransformer {
        static final IllegalStateException FAILURE = new IllegalStateException("boom");
        boolean called;

        @Override
        public byte[] transform(String name, String transformedName, byte[] basicClass) {
            this.called = true;
            throw FAILURE;
        }
    }

    /** A checked throwable a transformer never declared, which only bytecode can throw. */
    static final class ThrowingChecked implements IClassTransformer {
        static final IOException FAILURE = new IOException("boom");

        @Override
        public byte[] transform(String name, String transformedName, byte[] basicClass) {
            return rethrow(FAILURE);
        }

        @SuppressWarnings("unchecked")
        private static <E extends Throwable> byte[] rethrow(Throwable cause) throws E {
            throw (E) cause;
        }
    }

    static final class ThrowingExplicit implements IExplicitTransformer {
        static final IllegalStateException FAILURE = new IllegalStateException("boom");

        @Override
        public byte[] transform(byte[] basicClass) {
            throw FAILURE;
        }
    }
}
