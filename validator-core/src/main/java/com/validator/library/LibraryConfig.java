package com.validator.library;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.io.File;
import java.io.FileInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.net.URISyntaxException;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.util.ArrayList;
import java.util.List;
import java.util.Properties;

/**
 * Configuration for SysML v2 standard library paths and optional DS_Views library.
 *
 * Supports multiple configuration methods:
 * 1. System property: -Dsysml.library.path=/path/to/sysml.library
 * 2. Environment variable: SYSML_LIBRARY_PATH
 * 3. Configuration file: validator.properties
 * 4. Default search paths: first the libraries exported from CATIA Magic / Cameo into
 *    "CATIA_SysML Libraries/exported/<release>" (git-ignored; written by
 *    utilityScripts/export-cameo-libraries.groovy), then a SysML-v2-Release checkout
 *
 * DS_Views (Cameo Systems Modeler proprietary library):
 * 1. System property: -Dds.views.library.path=/path/to/DS_Views
 * 2. Environment variable: DS_VIEWS_LIBRARY_PATH
 * 3. Configuration file: validator.properties (ds.views.library.path=...)
 * 4. Default search paths (Cameo installation directories, then the bundled
 *    "CATIA_SysML Libraries/26xR2" folder)
 */
public class LibraryConfig {
    private static final Logger LOGGER = LoggerFactory.getLogger(LibraryConfig.class);

    private static final String SYSML_LIBRARY_PROPERTY = "sysml.library.path";
    private static final String SYSML_LIBRARY_ENV = "SYSML_LIBRARY_PATH";
    private static final String DS_VIEWS_LIBRARY_PROPERTY = "ds.views.library.path";
    private static final String DS_VIEWS_LIBRARY_ENV = "DS_VIEWS_LIBRARY_PATH";
    private static final String CONFIG_FILE = "validator.properties";
    private static final String BUNDLED_DS_LIBRARY = "CATIA_SysML Libraries/26xR2";
    /** Libraries exported from a local Cameo install. Git-ignored: they are Dassault's, not ours to publish. */
    static final String EXPORTED_LIBRARIES = "CATIA_SysML Libraries/exported";

    /** True when the standard library came from a Cameo export that also holds the Dassault libraries. */
    private boolean exportedHasDassault;

    private final List<Path> libraryPaths = new ArrayList<>();
    private final List<Path> dsViewsPaths = new ArrayList<>();

    public LibraryConfig() {
        loadConfiguration();
    }

    private void loadConfiguration() {
        // Load standard SysML v2 library
        loadStandardLibrary();

        // Load optional DS_Views library (Cameo)
        loadDSViewsLibrary();
    }

    private void loadStandardLibrary() {
        // 1. Check system property
        String sysProp = System.getProperty(SYSML_LIBRARY_PROPERTY);
        if (sysProp != null && !sysProp.isEmpty()) {
            addLibraryPath(sysProp);
            LOGGER.info("Using library path from system property: {}", sysProp);
        }

        // 2. Check environment variable
        String envVar = System.getenv(SYSML_LIBRARY_ENV);
        if (envVar != null && !envVar.isEmpty()) {
            addLibraryPath(envVar);
            LOGGER.info("Using library path from environment: {}", envVar);
        }

        // 3. Check configuration file
        loadFromConfigFile();

        // 4. Try default search paths
        if (libraryPaths.isEmpty()) {
            tryDefaultPaths();
        }

        if (libraryPaths.isEmpty()) {
            LOGGER.warn("No SysML v2 library paths configured. "
                + "Import validation will be limited.");
            LOGGER.info("To configure library path, use one of:");
            LOGGER.info("  - System property: -D{}=/path/to/sysml.library",
                SYSML_LIBRARY_PROPERTY);
            LOGGER.info("  - Environment variable: {}=/path/to/sysml.library",
                SYSML_LIBRARY_ENV);
            LOGGER.info("  - Config file: {} with property: {}",
                CONFIG_FILE, SYSML_LIBRARY_PROPERTY);
        }
    }

    private void loadDSViewsLibrary() {
        // 1. Check system property
        String sysProp = System.getProperty(DS_VIEWS_LIBRARY_PROPERTY);
        if (sysProp != null && !sysProp.isEmpty()) {
            addDSViewsPath(sysProp);
            LOGGER.info("Using DS_Views library from system property: {}", sysProp);
            return;
        }

        // 2. Check environment variable
        String envVar = System.getenv(DS_VIEWS_LIBRARY_ENV);
        if (envVar != null && !envVar.isEmpty()) {
            addDSViewsPath(envVar);
            LOGGER.info("Using DS_Views library from environment: {}", envVar);
            return;
        }

        // 3. Check configuration file
        loadDSViewsFromConfigFile();

        // 4. Try default search paths (Cameo installation). A Cameo export already holds the
        //    Dassault libraries, and loading a second copy would duplicate every package.
        if (dsViewsPaths.isEmpty() && exportedHasDassault) {
            LOGGER.info("DS libraries come with the Cameo export on the library path");
            return;
        }
        if (dsViewsPaths.isEmpty()) {
            tryDefaultDSViewsPaths();
        }

        if (dsViewsPaths.isEmpty()) {
            LOGGER.info("DS_Views library not configured (optional). "
                + "Cameo-specific view imports will show warnings.");
            LOGGER.debug("To enable DS_Views validation:");
            LOGGER.debug("  - System property: -D{}=/path/to/DS_Views",
                DS_VIEWS_LIBRARY_PROPERTY);
            LOGGER.debug("  - Environment variable: {}=/path/to/DS_Views",
                DS_VIEWS_LIBRARY_ENV);
        } else {
            LOGGER.info("DS_Views library configured: {} paths", dsViewsPaths.size());
        }
    }

    private void loadFromConfigFile() {
        File configFile = new File(CONFIG_FILE);
        if (configFile.exists()) {
            try (InputStream input = new FileInputStream(configFile)) {
                Properties prop = new Properties();
                prop.load(input);
                String path = prop.getProperty(SYSML_LIBRARY_PROPERTY);
                if (path != null && !path.isEmpty()) {
                    addLibraryPath(path);
                    LOGGER.info("Using library path from config file: {}", path);
                }
            } catch (IOException e) {
                LOGGER.warn("Failed to load config file {}: {}",
                    CONFIG_FILE, e.getMessage());
            }
        }
    }

    private void loadDSViewsFromConfigFile() {
        File configFile = new File(CONFIG_FILE);
        if (configFile.exists()) {
            try (InputStream input = new FileInputStream(configFile)) {
                Properties prop = new Properties();
                prop.load(input);
                String path = prop.getProperty(DS_VIEWS_LIBRARY_PROPERTY);
                if (path != null && !path.isEmpty()) {
                    addDSViewsPath(path);
                    LOGGER.info("Using DS_Views library from config file: {}", path);
                }
            } catch (IOException e) {
                LOGGER.warn("Failed to load DS_Views from config file {}: {}",
                    CONFIG_FILE, e.getMessage());
            }
        }
    }

    private void tryDefaultPaths() {
        // Libraries exported from the local Cameo install, the same ones Cameo validates against
        Path exported = findExportedLibrary();
        if (exported != null) {
            addLibraryPath(exported.toString());
            exportedHasDassault = containsDassaultLibrary(exported);
            LOGGER.info("Using the libraries exported from Cameo: {}", exported);
            return;
        }

        // Common locations for SysML v2 Release
        List<String> defaultPaths = List.of(
            "../SysML-v2-Release/sysml.library",
            "../../SysML-v2-Release/sysml.library",
            "../sysml.library",
            "./sysml.library",
            System.getProperty("user.home") + "/SysML-v2-Release/sysml.library",
            "../SysML-v2-Release/sysml.library.kpar",
            "../../SysML-v2-Release/sysml.library.kpar",
            "../sysml.library.kpar",
            "./sysml.library.kpar",
            System.getProperty("user.home") + "/SysML-v2-Release/sysml.library.kpar"
        );

        for (String pathStr : defaultPaths) {
            File file = new File(pathStr);
            if (file.exists() && (file.isDirectory() || (file.isFile() && file.getName().endsWith(".kpar")))) {
                addLibraryPath(pathStr);
                LOGGER.info("Found library at default path: {}", pathStr);
                return;
            }
        }
    }

    private void tryDefaultDSViewsPaths() {
        // Common locations for Cameo DS_Views library
        List<String> defaultPaths = new ArrayList<>();

        // Add Cameo installation paths (Windows)
        String programFiles = System.getenv("ProgramFiles");
        if (programFiles != null) {
            defaultPaths.add(programFiles + "/NoMagic/Cameo Systems Modeler/plugins/DS_Views");
            defaultPaths.add(programFiles + "/Dassault Systemes/Cameo/plugins/DS_Views");
        }

        // Add user workspace
        String userHome = System.getProperty("user.home");
        if (userHome != null) {
            defaultPaths.add(userHome + "/.cameo/libraries/DS_Views");
            defaultPaths.add(userHome + "/CameoWorkspace/libraries/DS_Views");
        }

        // Check current project
        defaultPaths.add("./DS_Views");
        defaultPaths.add("../DS_Views");

        // Fall back to the Dassault libraries bundled with this repository
        defaultPaths.add("./" + BUNDLED_DS_LIBRARY);
        Path bundled = findBundledDSLibrary();
        if (bundled != null) {
            defaultPaths.add(bundled.toString());
        }

        for (String pathStr : defaultPaths) {
            File dir = new File(pathStr);
            if (dir.exists() && dir.isDirectory()) {
                addDSViewsPath(pathStr);
                LOGGER.info("Found DS_Views at default path: {}", pathStr);
                return;
            }
        }
    }

    /**
     * Finds the newest release folder under {@value #EXPORTED_LIBRARIES}, looking in the working
     * directory and then walking up from where this class was loaded. A release folder is any
     * sub-folder that holds .sysml or .kerml files; the most recently modified one wins.
     */
    static Path findExportedLibrary() {
        List<Path> roots = new ArrayList<>();
        roots.add(Paths.get(EXPORTED_LIBRARIES));
        try {
            var source = LibraryConfig.class.getProtectionDomain().getCodeSource();
            if (source != null) {
                for (Path dir = Paths.get(source.getLocation().toURI()).getParent(); dir != null;
                        dir = dir.getParent()) {
                    roots.add(dir.resolve(EXPORTED_LIBRARIES));
                }
            }
        } catch (URISyntaxException | SecurityException | IllegalArgumentException e) {
            LOGGER.debug("Could not locate exported Cameo libraries: {}", e.getMessage());
        }
        for (Path root : roots) {
            File[] releases = root.toFile().listFiles(File::isDirectory);
            if (releases == null) {
                continue;
            }
            Path newest = null;
            long newestTime = Long.MIN_VALUE;
            for (File release : releases) {
                if (holdsModelFiles(release.toPath()) && release.lastModified() > newestTime) {
                    newest = release.toPath();
                    newestTime = release.lastModified();
                }
            }
            if (newest != null) {
                return newest.toAbsolutePath().normalize();
            }
        }
        return null;
    }

    private static boolean holdsModelFiles(Path dir) {
        try (var files = java.nio.file.Files.walk(dir)) {
            return files.anyMatch(p -> {
                String n = p.getFileName().toString();
                return n.endsWith(".sysml") || n.endsWith(".kerml");
            });
        } catch (IOException | java.io.UncheckedIOException e) {
            return false;
        }
    }

    private static boolean containsDassaultLibrary(Path dir) {
        try (var files = java.nio.file.Files.walk(dir)) {
            return files.anyMatch(p -> p.getFileName().toString().startsWith("DassaultSystemes"));
        } catch (IOException | java.io.UncheckedIOException e) {
            return false;
        }
    }

    /**
     * Locates the bundled Dassault library folder by walking up from where this class was
     * loaded (the CLI jar or target/classes), so it is found whatever the working directory.
     */
    static Path findBundledDSLibrary() {
        try {
            var source = LibraryConfig.class.getProtectionDomain().getCodeSource();
            if (source == null) {
                return null;
            }
            for (Path dir = Paths.get(source.getLocation().toURI()).getParent(); dir != null;
                    dir = dir.getParent()) {
                Path candidate = dir.resolve(BUNDLED_DS_LIBRARY);
                if (candidate.toFile().isDirectory()) {
                    return candidate;
                }
            }
        } catch (URISyntaxException | SecurityException | IllegalArgumentException e) {
            LOGGER.debug("Could not locate bundled DS library: {}", e.getMessage());
        }
        return null;
    }

    private void addLibraryPath(String pathStr) {
        Path path = Paths.get(pathStr).toAbsolutePath().normalize();
        if (!libraryPaths.contains(path)) {
            libraryPaths.add(path);
        }
    }

    private void addDSViewsPath(String pathStr) {
        Path path = Paths.get(pathStr).toAbsolutePath().normalize();
        File dir = path.toFile();
        if (!dir.exists()) {
            LOGGER.warn("DS_Views path does not exist: {}", pathStr);
            return;
        }
        if (!dir.isDirectory()) {
            LOGGER.warn("DS_Views path is not a directory: {}", pathStr);
            return;
        }
        if (!dsViewsPaths.contains(path)) {
            dsViewsPaths.add(path);
        }
    }

    public List<Path> getLibraryPaths() {
        return new ArrayList<>(libraryPaths);
    }

    public List<Path> getDSViewsPaths() {
        return new ArrayList<>(dsViewsPaths);
    }

    public boolean hasLibraryPaths() {
        return !libraryPaths.isEmpty();
    }

    public boolean hasDSViewsPaths() {
        return !dsViewsPaths.isEmpty();
    }
}
