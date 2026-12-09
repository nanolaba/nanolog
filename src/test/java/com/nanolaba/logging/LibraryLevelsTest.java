package com.nanolaba.logging;

import org.example.storage.Storage;
import org.example.storage.gzip.Gzip;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.URL;
import java.net.URLClassLoader;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.Comparator;
import java.util.Enumeration;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.function.BiConsumer;
import java.util.jar.JarOutputStream;
import java.util.stream.Stream;
import java.util.zip.ZipEntry;

import static com.nanolaba.logging.LogEntry.LogEntryLevel.DEBUG;
import static com.nanolaba.logging.LogEntry.LogEntryLevel.ERROR;
import static com.nanolaba.logging.LogEntry.LogEntryLevel.INFO;
import static com.nanolaba.logging.LogEntry.LogEntryLevel.TRACE;
import static com.nanolaba.logging.LogEntry.LogEntryLevel.WARN;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * The levels that a library ships for its own classes in {@code META-INF/nanolog/levels.properties} (#122). The library
 * is {@link Storage} and {@link Gzip}, whose class files each test copies into a jar or directory of its own, next to a
 * levels file, and loads from there.
 */
class LibraryLevelsTest extends AbstractLoggerTest {

    private static final String NL = System.lineSeparator();

    private final Map<String, String> environment = new HashMap<>();
    private final ClassLoader original = Thread.currentThread().getContextClassLoader();
    private final List<URLClassLoader> loaders = new ArrayList<>();
    private Path temp;

    @BeforeEach
    public void setUp() throws IOException {
        DefaultLoggerCreator.environment = environment::get;
        temp = Files.createTempDirectory("nanolog-library-levels");
    }

    @AfterEach
    public void tearDown() throws IOException {
        Thread.currentThread().setContextClassLoader(original);
        DefaultLoggerCreator.environment = System::getenv;
        for (String key : System.getProperties().stringPropertyNames()) {
            if (key.startsWith(DefaultLoggerCreator.PROPERTY_PREFIX)) {
                System.clearProperty(key);
            }
        }
        LOG.init();
        for (URLClassLoader loader : loaders) {
            loader.close();
        }
        try (Stream<Path> files = Files.walk(temp)) {
            files.sorted(Comparator.reverseOrder()).forEach(path -> path.toFile().delete());
        }
    }

    /**
     * A directory with a levels file, unless {@code levels} is {@code null}, and the class files of these classes.
     */
    private URL directory(String name, String levels, Class<?>... classes) throws IOException {
        Path dir = Files.createDirectories(temp.resolve(name));
        if (levels != null) {
            Path file = dir.resolve(DefaultLoggerCreator.LIBRARY_LEVELS_FILE);
            Files.createDirectories(file.getParent());
            Files.write(file, levels.getBytes(StandardCharsets.ISO_8859_1));
        }
        for (Class<?> type : classes) {
            Path file = dir.resolve(path(type));
            Files.createDirectories(file.getParent());
            Files.write(file, classFile(type));
        }
        return dir.toUri().toURL();
    }

    /**
     * A jar with a levels file and the class files of these classes.
     */
    private URL jar(String name, String levels, Class<?>... classes) throws IOException {
        Path jar = temp.resolve(name + ".jar");
        try (OutputStream out = Files.newOutputStream(jar); JarOutputStream zip = new JarOutputStream(out)) {
            zip.putNextEntry(new ZipEntry(DefaultLoggerCreator.LIBRARY_LEVELS_FILE));
            zip.write(levels.getBytes(StandardCharsets.ISO_8859_1));
            zip.closeEntry();
            for (Class<?> type : classes) {
                zip.putNextEntry(new ZipEntry(path(type)));
                zip.write(classFile(type));
                zip.closeEntry();
            }
        }
        return jar.toUri().toURL();
    }

    private static String path(Class<?> type) {
        return type.getName().replace('.', '/') + ".class";
    }

    private static byte[] classFile(Class<?> type) throws IOException {
        try (InputStream in = type.getResourceAsStream("/" + path(type))) {
            byte[] buffer = new byte[64 * 1024];
            int length = 0;
            for (int read; (read = in.read(buffer, length, buffer.length - length)) > 0; ) {
                length += read;
            }
            return Arrays.copyOf(buffer, length);
        }
    }

    private URLClassLoader loader(URL... locations) {
        return keep(new URLClassLoader(locations, null));
    }

    private URLClassLoader keep(URLClassLoader loader) {
        loaders.add(loader);
        return loader;
    }

    /**
     * The class of this name as the loader defines it from its own jar or directory.
     */
    private static Class<?> load(ClassLoader loader, Class<?> type) throws ClassNotFoundException {
        Class<?> loaded = Class.forName(type.getName(), false, loader);
        assertTrue(loaded != type, "a class of its own location");
        return loaded;
    }

    /**
     * A {@code ConsoleLogger} created while the context class loader is this one, which lists the levels files.
     */
    private ConsoleLogger logger(ClassLoader loader) {
        try {
            Thread.currentThread().setContextClassLoader(loader);
            return new ConsoleLogger();
        } finally {
            Thread.currentThread().setContextClassLoader(original);
        }
    }

    private static String enabled(ConsoleLogger logger, Class<?> type) {
        StringBuilder levels = new StringBuilder();
        for (LogEntry.LogEntryLevel level : LogEntry.LogEntryLevel.values()) {
            if (logger.isEnabled(level, type)) {
                levels.append(levels.length() == 0 ? "" : " ").append(level);
            }
        }
        return levels.toString();
    }

    @Test
    public void testALibraryKeepsTheDetailsOfItsOwnClassesOff() throws Exception {
        URLClassLoader library = loader(directory("library", "org.example.storage=INFO", Storage.class));
        Class<?> storage = load(library, Storage.class);

        ConsoleLogger logger = logger(library);

        assertEquals("INFO WARN ERROR", enabled(logger, storage));
        assertEquals("", getErrAndClear());
    }

    @Test
    public void testALibraryInAJar() throws Exception {
        URLClassLoader library = loader(jar("library", "org.example.storage=WARN", Storage.class));

        assertEquals("WARN ERROR", enabled(logger(library), load(library, Storage.class)));
    }

    @Test
    public void testThroughLog() throws Exception {
        URLClassLoader library = loader(jar("library", "org.example.storage=INFO", Storage.class));
        Class<?> storage = load(library, Storage.class);
        LOG.init(logger(library).setShowDate(false));

        LOG.debug(storage, "The size of 1 is not kept");
        LOG.info(storage, "Storage created");

        assertEquals("INFO [Storage] Storage created" + NL, getOutAndClear());
    }

    @Test
    public void testTheSamePackageElsewhereIsNotCovered() throws Exception {
        URLClassLoader library = loader(directory("library", "org.example.storage=INFO"));
        URLClassLoader other = loader(directory("other", null, Storage.class));

        ConsoleLogger logger = logger(library);

        assertEquals("TRACE DEBUG INFO WARN ERROR", enabled(logger, load(other, Storage.class)), "a jar without the file");
        assertEquals("TRACE DEBUG INFO WARN ERROR", enabled(logger, Storage.class), "the test classes");
    }

    @Test
    public void testALibraryCannotSetTheLevelsOfTheJdkOrOfNanolog() throws Exception {
        URLClassLoader library = loader(directory("library", "java.lang=OFF\ncom.nanolaba=OFF\norg=OFF", Storage.class));

        ConsoleLogger logger = logger(library);

        assertEquals("TRACE DEBUG INFO WARN ERROR", enabled(logger, String.class));
        assertEquals("TRACE DEBUG INFO WARN ERROR", enabled(logger, LOG.class));
        assertEquals("", enabled(logger, load(library, Storage.class)), "its own classes");
    }

    @Test
    public void testEachLibraryKeepsItsOwnLevels() throws Exception {
        URL first = directory("first", "org.example.storage=INFO", Storage.class);
        URL second = jar("second", "org.example.storage=ERROR", Storage.class);

        ConsoleLogger logger = logger(loader(first, second));

        assertEquals("INFO WARN ERROR", enabled(logger, load(loader(first), Storage.class)));
        assertEquals("ERROR", enabled(logger, load(loader(second), Storage.class)));
    }

    @Test
    public void testTheMostSpecificRuleOfTheLibraryWins() throws Exception {
        URLClassLoader library = loader(directory("library",
                                                  "org.example=OFF\norg.example.storage=WARN\norg.example.storage.Storage=DEBUG",
                                                  Storage.class, Storage.Chunk.class, Gzip.class));

        ConsoleLogger logger = logger(library);

        assertEquals("DEBUG INFO WARN ERROR", enabled(logger, load(library, Storage.class)));
        assertEquals("DEBUG INFO WARN ERROR", enabled(logger, load(library, Storage.Chunk.class)), "its enclosing class");
        assertEquals("WARN ERROR", enabled(logger, load(library, Gzip.class)), "its package");
    }

    @Test
    public void testTheLowestLevelOfALibrary() throws Exception {
        URLClassLoader library = loader(directory("library", "org.example.storage=TRACE", Storage.class));

        assertEquals("TRACE DEBUG INFO WARN ERROR", enabled(logger(library), load(library, Storage.class)));
    }

    @Test
    public void testARuleOfTheApplicationWins() throws Exception {
        URLClassLoader library = loader(directory("library", "org.example.storage=INFO", Storage.class, Gzip.class));
        System.setProperty("nanolog.level.org.example.storage.gzip", "TRACE");
        // a package around the one of the library
        System.setProperty("nanolog.levels", "org.example=DEBUG");

        ConsoleLogger logger = logger(library);

        assertEquals("TRACE DEBUG INFO WARN ERROR", enabled(logger, load(library, Gzip.class)));
        assertEquals("DEBUG INFO WARN ERROR", enabled(logger, load(library, Storage.class)));
    }

    @Test
    public void testTheGlobalLevelOfTheApplicationWins() throws Exception {
        URLClassLoader library = loader(directory("library", "org.example.storage=INFO", Storage.class));
        environment.put("NANOLOG_LEVEL", "DEBUG");

        assertEquals("DEBUG INFO WARN ERROR", enabled(logger(library), load(library, Storage.class)));
    }

    @Test
    public void testALibraryNeverShowsMoreThanTheGlobalLevel() throws Exception {
        URLClassLoader library = loader(directory("library", "org.example.storage=TRACE", Storage.class));
        System.setProperty(DefaultLoggerCreator.PROPERTY_LEVEL, "WARN");

        assertEquals("WARN ERROR", enabled(logger(library), load(library, Storage.class)));
    }

    @Test
    public void testAgentModeKeepsItsDefault() throws Exception {
        URLClassLoader library = loader(directory("library", "org.example.storage=DEBUG\norg.example.storage.gzip=ERROR",
                                                  Storage.class, Gzip.class));
        ConsoleLogger logger = logger(library);

        logger.useAgentDefaults();

        assertEquals("WARN ERROR", enabled(logger, load(library, Storage.class)));
        assertEquals("ERROR", enabled(logger, load(library, Gzip.class)));
    }

    @Test
    public void testSetLevelWins() throws Exception {
        URLClassLoader library = loader(directory("library", "org.example.storage=INFO", Storage.class));
        Class<?> storage = load(library, Storage.class);
        ConsoleLogger logger = logger(library);

        logger.setLevel("LOUD");
        assertEquals("INFO WARN ERROR", enabled(logger, storage), "an invalid level sets nothing");
        getErrAndClear();

        logger.setLevel(DEBUG);
        assertEquals("DEBUG INFO WARN ERROR", enabled(logger, storage));
    }

    @Test
    public void testEachSwitchSetterWinsForItsOwnLevel() throws Exception {
        URLClassLoader library = loader(directory("library", "org.example.storage=OFF", Storage.class));
        Class<?> storage = load(library, Storage.class);
        Map<LogEntry.LogEntryLevel, BiConsumer<ConsoleLogger, Boolean>> setters = new HashMap<>();
        setters.put(TRACE, ConsoleLogger::setTraceEnabled);
        setters.put(DEBUG, ConsoleLogger::setDebugEnabled);
        setters.put(INFO, ConsoleLogger::setInfoEnabled);
        setters.put(WARN, ConsoleLogger::setWarnEnabled);
        setters.put(ERROR, ConsoleLogger::setErrorEnabled);

        for (LogEntry.LogEntryLevel level : LogEntry.LogEntryLevel.values()) {
            ConsoleLogger logger = logger(library);
            setters.get(level).accept(logger, true);
            assertEquals(level.name(), enabled(logger, storage));
        }
    }

    @Test
    public void testResetLevelsForgetsTheSettersAndKeepsTheLibrary() throws Exception {
        URLClassLoader library = loader(directory("library", "org.example.storage=INFO", Storage.class));
        Class<?> storage = load(library, Storage.class);
        ConsoleLogger logger = logger(library);

        logger.setLevel(TRACE).resetLevels();

        assertEquals("INFO WARN ERROR", enabled(logger, storage));
    }

    @Test
    public void testRulesSetAtRunTimeKeepTheLibrary() throws Exception {
        URLClassLoader library = loader(directory("library", "org.example.storage=INFO", Storage.class));
        Class<?> storage = load(library, Storage.class);
        ConsoleLogger logger = logger(library);
        assertEquals("INFO WARN ERROR", enabled(logger, storage));

        logger.setLevel("org.example.storage", "TRACE");
        assertEquals("TRACE DEBUG INFO WARN ERROR", enabled(logger, storage));

        logger.clearLevel("org.example.storage");
        assertEquals("INFO WARN ERROR", enabled(logger, storage), "the rule of the library is back");
    }

    @Test
    public void testInvalidItemsAreReported() throws Exception {
        String file = "nanolog.level=DEBUG\n" +
                      "nanolog.level.org.example.storage=DEBUG\n" +
                      "*=OFF\n" +
                      "=OFF\n" +
                      "org..example=OFF\n" +
                      "org.example.=OFF\n" +
                      "1org=OFF\n" +
                      "org.ex*ample=OFF\n" +
                      "org.example.storage=LOUD\n" +
                      "org.example.storage.Storage=WARN\n";
        URL location = directory("library", file, Storage.class);
        URLClassLoader library = loader(location);
        String levels = String.valueOf(library.getResource(DefaultLoggerCreator.LIBRARY_LEVELS_FILE));

        ConsoleLogger logger = logger(library);

        List<String> expected = new ArrayList<>();
        for (String item : new String[]{"nanolog.level=DEBUG", "nanolog.level.org.example.storage=DEBUG", "*=OFF", "=OFF",
                                        "org..example=OFF", "org.example.=OFF", "1org=OFF", "org.ex*ample=OFF"}) {
            expected.add("[NANOLOG] Invalid item \"" + item + "\" in " + levels + ": a library sets the levels of its own packages " +
                         "and classes, as com.acme.lib=INFO; ignored");
        }
        expected.add("[NANOLOG] Invalid level \"LOUD\" for \"org.example.storage\" in " + levels +
                     ": expected TRACE, DEBUG, INFO, WARN, ERROR or OFF; ignored");
        assertEquals(new HashSet<>(expected), new HashSet<>(Arrays.asList(getErrAndClear().split(NL))));
        assertEquals("WARN ERROR", enabled(logger, load(library, Storage.class)), "the valid item applies");
    }

    @Test
    public void testJavaNames() {
        assertTrue(LibraryLevels.isJavaName("org.example.storage"));
        assertTrue(LibraryLevels.isJavaName("org.example.Storage$Chunk"));
        assertTrue(LibraryLevels.isJavaName("a"));
        assertTrue(LibraryLevels.isJavaName("_x.y1"));
        // U+1D400, an identifier letter outside the BMP
        assertTrue(LibraryLevels.isJavaName("org.x" + new String(Character.toChars(0x1D400))));
        assertTrue(LibraryLevels.isJavaName(new String(Character.toChars(0x1D400)) + ".x"));
        assertFalse(LibraryLevels.isJavaName(""));
        assertFalse(LibraryLevels.isJavaName("org."));
        assertFalse(LibraryLevels.isJavaName(".org"));
        assertFalse(LibraryLevels.isJavaName("org.1x"));
        assertFalse(LibraryLevels.isJavaName("org.x-y"));
    }

    @Test
    public void testAFileThatCannotBeReadIsReported() throws Exception {
        URL missing = temp.resolve("missing").resolve(DefaultLoggerCreator.LIBRARY_LEVELS_FILE).toUri().toURL();

        ConsoleLogger logger = logger(listing(missing));

        String err = getErrAndClear();
        assertTrue(err.startsWith("[NANOLOG] The levels of a library cannot be read from " + missing + ": java.io."), err);
        assertTrue(err.endsWith("; they are ignored" + NL), err);
        assertEquals("TRACE DEBUG INFO WARN ERROR", enabled(logger, Storage.class));
    }

    @Test
    public void testAJarIsNotKeptOpen() throws Exception {
        // a cached jar would stay open: Windows could not replace it, and elsewhere its old content would be read again
        URL jar = jar("library", "org.example.storage=LOUD");
        URL levels = new URL("jar:" + jar + "!/" + DefaultLoggerCreator.LIBRARY_LEVELS_FILE);
        logger(listing(levels));
        assertTrue(getErrAndClear().contains("Invalid level \"LOUD\""));

        Files.delete(Paths.get(jar.toURI()));
        jar("library", "org.example.storage=QUIET");
        logger(listing(levels));

        assertTrue(getErrAndClear().contains("Invalid level \"QUIET\""));
    }

    @Test
    public void testAFileWhoseUrlDoesNotEndWithItsNameIsSkipped() throws Exception {
        Path other = temp.resolve("other.properties");
        Files.write(other, "*=OFF".getBytes(StandardCharsets.ISO_8859_1));

        logger(listing(other.toUri().toURL()));

        assertEquals("", getErrAndClear());
    }

    /**
     * A class loader whose levels files are these.
     */
    private URLClassLoader listing(URL... files) {
        return keep(new URLClassLoader(new URL[0], null) {
            @Override
            public Enumeration<URL> getResources(String name) {
                return Collections.enumeration(Arrays.asList(files));
            }
        });
    }

    @Test
    public void testAClassLoaderThatCannotListTheFilesGivesNoLevels() throws Exception {
        URL location = directory("library", "org.example.storage=OFF", Storage.class);
        URLClassLoader library = keep(new URLClassLoader(new URL[]{location}, null) {
            @Override
            public Enumeration<URL> getResources(String name) throws IOException {
                throw new IOException("denied");
            }
        });

        ConsoleLogger logger = logger(library);

        assertEquals("TRACE DEBUG INFO WARN ERROR", enabled(logger, load(library, Storage.class)));
        assertEquals("", getErrAndClear());
    }

    @Test
    public void testAClassWhoseClassFileIsNotFoundIsNotCovered() throws Exception {
        URL location = directory("library", "org.example.storage=OFF", Storage.class);
        URL elsewhere = new URL(location, "elsewhere/org/example/storage/Storage.class");
        URL odd = new URL(location, "org/example/storage/Storage.class?odd");

        assertEquals("TRACE DEBUG INFO WARN ERROR", enabledWith(location, name -> null));
        assertEquals("TRACE DEBUG INFO WARN ERROR", enabledWith(location, name -> elsewhere));
        assertEquals("TRACE DEBUG INFO WARN ERROR", enabledWith(location, name -> odd));
        assertEquals("TRACE DEBUG INFO WARN ERROR", enabledWith(location, name -> {
            throw new IllegalStateException("denied");
        }));
    }

    /**
     * The levels enabled for {@link Storage} of a library whose class loader finds class files through this function.
     */
    private String enabledWith(URL location, java.util.function.Function<String, URL> classFiles) throws Exception {
        URLClassLoader library = keep(new URLClassLoader(new URL[]{location}, null) {
            @Override
            public URL getResource(String name) {
                return name.endsWith(".class") ? classFiles.apply(name) : super.getResource(name);
            }
        });
        return enabled(logger(library), load(library, Storage.class));
    }
}
