package top.outlands.foundation;

import joptsimple.OptionParser;
import joptsimple.OptionSet;
import joptsimple.OptionSpec;
import net.minecraft.launchwrapper.ITweaker;
import top.outlands.foundation.boot.ActualClassLoader;
import top.outlands.foundation.transformer.ASMClassWriterTransformer;
import top.outlands.foundation.transformer.ASMVisitorTransformer;

import java.io.File;
import java.lang.invoke.MethodHandle;
import java.lang.invoke.MethodHandles;
import java.lang.invoke.MethodType;
import java.util.*;

import static net.minecraft.launchwrapper.Launch.*;
import static top.outlands.foundation.TransformerDelegate.*;
import static top.outlands.foundation.boot.Foundation.LOGGER;

public class LaunchHandler {


    public void launch(String[] args) {

        final OptionParser parser = new OptionParser();
        parser.allowsUnrecognizedOptions();

        final OptionSpec<String> profileOption = parser.accepts("version", "The version we launched with").withRequiredArg();
        final OptionSpec<File> gameDirOption = parser.accepts("gameDir", "Alternative game directory").withRequiredArg().ofType(File.class);
        final OptionSpec<File> assetsDirOption = parser.accepts("assetsDir", "Assets directory").withRequiredArg().ofType(File.class);
        final OptionSpec<String> tweakClassOption = parser.accepts("tweakClass", "Tweak class(es) to load").withRequiredArg();
        final OptionSpec<String> nonOption = parser.nonOptions();

        final OptionSet options = parser.parse(args);
        minecraftHome = options.valueOf(gameDirOption);
        if (minecraftHome != null) minecraftHome = minecraftHome.getAbsoluteFile();
        assetsDir = options.valueOf(assetsDirOption);
        if (assetsDir != null) assetsDir = assetsDir.getAbsoluteFile();
        final String profileName = options.valueOf(profileOption);
        final List<String> tweakClassNames = new ArrayList<>(options.valuesOf(tweakClassOption));

        final List<String> argumentList = new ArrayList<>();
        blackboard = new HashMap<>();
        Thread.currentThread().setContextClassLoader(classLoader);
        fillTransformerHolder(ActualClassLoader.getTransformerHolder());

        TransformerDelegate.registerExplicitTransformer(
                new ASMVisitorTransformer(),
                "org.objectweb.asm.FieldVisitor",
                "org.objectweb.asm.ClassVisitor",
                "org.objectweb.asm.MethodVisitor"
        );
        TransformerDelegate.registerExplicitTransformer(
                new ASMClassWriterTransformer(),
                "org.objectweb.asm.ClassWriter"
        );
        try {
            classLoader.findClass("net.minecraft.launchwrapper.IClassTransformer");
            classLoader.findClass("net.minecraft.launchwrapper.ITweaker");
            classLoader.findClass("net.minecraft.launchwrapper.IClassNameTransformer");
            classLoader.findClass("org.objectweb.asm.FieldVisitor");
            classLoader.findClass("org.objectweb.asm.ClassVisitor");
            classLoader.findClass("org.objectweb.asm.MethodVisitor");
            classLoader.findClass("org.objectweb.asm.ClassWriter");
        } catch (ClassNotFoundException e) {
            LOGGER.error("Can't find ASM", e);
        }
        classLoader.addTransformerExclusion("org.objectweb.asm.");

        blackboard.put("TweakClasses", tweakClassNames);
        blackboard.put("ArgumentList", argumentList);

        final Set<String> allTweakerNames = new HashSet<>();
        final List<ITweaker> allTweakers = new ArrayList<>();
        try {
            final List<ITweaker> tweakers = new ArrayList<>(tweakClassNames.size() + 1);
            blackboard.put("Tweaks", tweakers);
            ITweaker primaryTweaker = null;
            do {
                while (!tweakClassNames.isEmpty()) {
                    final String tweakName = tweakClassNames.getFirst();
                    if (allTweakerNames.contains(tweakName)) {
                        LOGGER.warn("Tweak name {} has already been visited -- skipping", tweakName);
                        tweakClassNames.removeFirst();
                        continue;
                    } else {
                        allTweakerNames.add(tweakName);
                    }
                    LOGGER.info("Loading tweak name {}", tweakName);

                    classLoader.addTransformerExclusion(tweakName.substring(0, tweakName.lastIndexOf('.')));
                    final ITweaker tweaker = (ITweaker) Class.forName(tweakName, true, classLoader).getConstructor().newInstance();
                    tweakers.add(tweaker);
                    
                    tweakClassNames.removeFirst();
                    if (primaryTweaker == null) {
                        LOGGER.info("Using primary tweak name {}", tweakName);
                        primaryTweaker = tweaker;
                    }
                }

                while (!tweakers.isEmpty()) {
                    final ITweaker tweaker = tweakers.getFirst();
                    LOGGER.info("Calling tweak {}", tweaker.toString());
                    tweaker.acceptOptions(options.valuesOf(nonOption), minecraftHome, assetsDir, profileName);
                    tweaker.injectIntoClassLoader(classLoader);
                    allTweakers.add(tweaker);
                    tweakers.remove(tweaker);
                }
            } while (!tweakClassNames.isEmpty());

            // Before the tweakers are asked for their arguments: that call loads classes, and a late
            // tweaker which preloads a mixin target expects the DEFAULT configurations to be in place
            // when it does. Announcing afterwards loads those classes in INIT, and a required DEFAULT
            // configuration whose target is already loaded then fails to prepare.
            enterMixinDefaultPhase();

            for (final ITweaker tweaker : allTweakers) {
                argumentList.addAll(Arrays.asList(tweaker.getLaunchArguments()));
            }

            final String launchTarget = primaryTweaker.getLaunchTarget();
            final Class<?> clazz = Class.forName(launchTarget, false, classLoader);

            // use MethodHandle instead of Method to make stacktrace cleaner
            final MethodHandle mainMethod = MethodHandles.lookup()
                .findStatic(clazz, "main", MethodType.methodType(void.class, String[].class));

            LOGGER.info("Launching wrapped minecraft {}", launchTarget);
            mainMethod.invoke((Object) argumentList.toArray(new String[0]));
        } catch (Throwable e) {
            LOGGER.fatal("Unable to launch", e);
            System.exit(1);
        }
    }

    /**
     * Announce the DEFAULT phase to the mixin subsystem. Every tweaker has been injected and the game
     * has not been started, which is precisely what the phase means; only the launcher knows this
     * moment, so it says so instead of having mixin derive it from a tweaker whose getLaunchArguments()
     * changes global state.
     *
     * <p>It is announced before the tweakers are asked for their launch arguments rather than after:
     * that call can load classes, and a late tweaker which preloads a mixin target relies on the
     * DEFAULT configurations being prepared by then. A target loaded while the phase is still INIT
     * cannot be mixed into, so a required DEFAULT configuration naming it fails to prepare and takes
     * the game down.</p>
     *
     * <p>The call is reflective because the subsystem lives in the launch class loader, not in the
     * loader this class came from: touching {@code MixinEnvironment} here would initialise a second
     * copy of it and answer for the wrong environment.</p>
     */
    private static void enterMixinDefaultPhase() {
        try {
            final Class<?> phaseClass = Class.forName("org.spongepowered.asm.mixin.MixinEnvironment$Phase", false, classLoader);
            final Object defaultPhase = phaseClass.getField("DEFAULT").get(null);
            Class.forName("org.spongepowered.asm.mixin.MixinEnvironment", true, classLoader)
                    .getMethod("setPhase", phaseClass).invoke(null, defaultPhase);
        } catch (ReflectiveOperationException | RuntimeException ex) {
            LOGGER.debug("Mixin subsystem is not present, no phase to enter", ex);
        }
    }

}
