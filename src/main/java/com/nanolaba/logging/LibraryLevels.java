package com.nanolaba.logging;

import java.io.IOException;
import java.io.InputStream;
import java.net.URL;
import java.net.URLConnection;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Enumeration;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Properties;

import static com.nanolaba.logging.DefaultLoggerCreator.LIBRARY_LEVELS_FILE;
import static com.nanolaba.logging.DefaultLoggerCreator.PROPERTY_PREFIX;
import static com.nanolaba.logging.DefaultLoggerCreator.printDiagnostic;

/**
 * The levels that libraries ship for their own classes in {@value DefaultLoggerCreator#LIBRARY_LEVELS_FILE}, one file
 * per jar or directory, each line {@code <package or class>=<level>} (#122). A rule applies only to the classes whose
 * class file lies in the same jar or directory as the file that names it, so a library cannot change the levels of the
 * application, of the JDK or of another library. Where the class files are not resources, as in a GraalVM native image,
 * no rule applies.
 * <p>
 * {@link ConsoleLogger} asks these rules only for a class without a rule of the application, and only for a level whose
 * switch the application left alone; they never enable a level that the switches turn off.
 */
final class LibraryLevels {

    /**
     * No rules: what a class path without such files gives.
     */
    static final LibraryLevels NONE = new LibraryLevels(Collections.<String, List<Rule>>emptyMap());

    /**
     * The rules by package or class name, each with the jar or directory of the file that named it; never modified.
     */
    private final Map<String, List<Rule>> rules;

    private LibraryLevels(Map<String, List<Rule>> rules) {
        this.rules = rules;
    }

    /**
     * One rule of one file.
     */
    private static final class Rule {

        /**
         * The jar or directory of the file, as the start of the URLs of its resources: {@code jar:file:/lib.jar!/}.
         */
        final String root;

        final int threshold;

        Rule(String root, int threshold) {
            this.root = root;
            this.threshold = threshold;
        }
    }

    /**
     * Reads every file on the class path of the configuration, the context class loader of the thread or the loader
     * of Nanolog. An invalid item is reported and left out; a file that cannot be read is reported and skipped; a class
     * loader that cannot list the files gives no rules. Never throws: a logger is created whatever the files hold.
     *
     * @return the rules, {@link #NONE} without any
     */
    static LibraryLevels read() {
        Map<String, List<Rule>> rules = new HashMap<>();
        try {
            Enumeration<URL> files = DefaultLoggerCreator.configurationLoader().getResources(LIBRARY_LEVELS_FILE);
            while (files.hasMoreElements()) {
                readFile(files.nextElement(), rules);
            }
        } catch (IOException | RuntimeException e) {
            // like the check of several nanolog.properties: a class loader that cannot list them has none to apply
        }
        return rules.isEmpty() ? NONE : new LibraryLevels(rules);
    }

    private static void readFile(URL file, Map<String, List<Rule>> rules) {
        String location = file.toString();
        if (!location.endsWith(LIBRARY_LEVELS_FILE)) {
            // no jar or directory to tell its classes by
            return;
        }
        String root = location.substring(0, location.length() - LIBRARY_LEVELS_FILE.length());
        Properties properties = new Properties();
        try {
            URLConnection connection = file.openConnection();
            // a cached jar stays open for the life of the JVM
            connection.setUseCaches(false);
            try (InputStream stream = connection.getInputStream()) {
                properties.load(stream);
            }
        } catch (IOException | RuntimeException e) {
            printDiagnostic("The levels of a library cannot be read from " + file + ": " + e + "; they are ignored");
            return;
        }
        for (String name : properties.stringPropertyNames()) {
            String level = properties.getProperty(name);
            if (name.startsWith(PROPERTY_PREFIX) || !isJavaName(name)) {
                printDiagnostic("Invalid item \"" + name + "=" + level + "\" in " + file + ": a library sets the levels of " +
                                "its own packages and classes, as com.acme.lib=INFO; ignored");
                continue;
            }
            int threshold = ConsoleLogger.thresholdNamed(level);
            if (threshold == ConsoleLogger.NO_RULE) {
                printDiagnostic("Invalid level \"" + level + "\" for \"" + name + "\" in " + file + ": expected " +
                                ConsoleLogger.EXPECTED_LEVELS + "; ignored");
                continue;
            }
            List<Rule> named = rules.get(name);
            if (named == null) {
                named = new ArrayList<>();
                rules.put(name, named);
            }
            named.add(new Rule(root, threshold));
        }
    }

    /**
     * Whether a name reads as a Java package or class name: identifiers separated by dots, {@code $} allowed.
     */
    static boolean isJavaName(String name) {
        for (String part : name.split("\\.", -1)) {
            if (part.isEmpty() || !Character.isJavaIdentifierStart(part.codePointAt(0)) ||
                !part.codePoints().skip(1).allMatch(Character::isJavaIdentifierPart)) {
                return false;
            }
        }
        return true;
    }

    /**
     * The threshold of the most specific rule for a class, among the rules of the file in the jar or directory of its
     * class file: the class itself, then its enclosing classes, then its packages from the innermost outwards.
     *
     * @return the threshold; {@code 0}, {@code TRACE}, which hides nothing, if no rule of its own library applies
     */
    int thresholdOf(Class<?> sourceClass) {
        if (rules.isEmpty()) {
            return 0;
        }
        String path = sourceClass.getName().replace('.', '/') + ".class";
        String name = sourceClass.getName();
        // looked up once a rule names the class or a package of it
        String classFile = null;
        while (true) {
            List<Rule> named = rules.get(name);
            if (named != null) {
                if (classFile == null) {
                    classFile = classFileOf(sourceClass, path);
                }
                for (Rule rule : named) {
                    if (classFile.equals(rule.root + path)) {
                        return rule.threshold;
                    }
                }
            }
            int cut = Math.max(name.lastIndexOf('.'), name.lastIndexOf('$'));
            if (cut == -1) {
                return 0;
            }
            name = name.substring(0, cut);
        }
    }

    /**
     * The URL of the class file of a class, {@code "null"} when the class file is not a resource; an empty string when
     * it cannot be looked up.
     */
    private static String classFileOf(Class<?> type, String path) {
        try {
            return String.valueOf(type.getResource("/" + path));
        } catch (Throwable e) {
            // a class loader that fails to look its classes up owns none of the rules
            return "";
        }
    }
}
