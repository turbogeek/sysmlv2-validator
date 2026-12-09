// export-cameo-libraries.groovy - copy the SysML v2 / KerML libraries that ship with CATIA Magic / Cameo into this
// repository, so the validator checks models against the same libraries Cameo uses.
//
// Run it once per Cameo release from MagicDraw (Tools > Macros, or the Groovy console). No project needs to be open.
//
// What it does
//   1. Finds the Cameo install folder.
//   2. Walks it and collects every library text file:
//        - loose *.sysml and *.kerml files
//        - *.sysml and *.kerml entries inside *.kpar archives and plugin *.jar files
//      Folders named samples, examples, test or tests are skipped: those are models, not libraries.
//   3. Writes them to  <validator repo>/CATIA_SysML Libraries/exported/<release>/  keeping their folder layout,
//      plus EXPORT_MANIFEST.txt (where each file came from, its size, when it was exported).
//
// The exported folder is git-ignored: the files are Dassault Systemes' and must not be pushed to the public repo.
// The validator picks up the newest exported release on its own when no library path is configured
// (see validator-core LibraryConfig.findExportedLibrary).
//
// Settings (JVM system properties, all optional; set them in the Groovy console with System.setProperty):
//   sysmlv2.validator.dir   the validator repo (default: the usual checkout folders below)
//   cameo.release           folder name for this release (default: taken from the install folder, e.g. 26xR2)
//   cameo.install.dir       the Cameo install folder (default: found from the running application)

import com.nomagic.magicdraw.core.Application
import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.Paths
import java.nio.file.StandardCopyOption
import java.util.zip.ZipEntry
import java.util.zip.ZipFile

class CameoLibraryExport {

    static final String TARGET_SUBDIR = "CATIA_SysML Libraries/exported"
    static final Set<String> SKIP_DIRS = ["samples", "examples", "example", "test", "tests", ".git"] as Set
    static final List<String> SUFFIXES = [".sysml", ".kerml"]

    static void log(String msg) {
        try {
            Application.getInstance().getGUILog().log("[export-libraries] " + msg)
        } catch (Throwable ignored) {
        }
        println("[export-libraries] " + msg)
    }

    /** The validator repo: the folder that holds validator-core and "CATIA_SysML Libraries". */
    static File findRepo() {
        List<String> candidates = []
        String property = System.getProperty("sysmlv2.validator.dir")
        if (property != null && !property.trim().isEmpty()) {
            candidates.add(property.trim())
        }
        String home = System.getProperty("user.home")
        candidates.add(new File(home, "Documents/GitHub/sysmlv2-validator").getAbsolutePath())
        candidates.add(new File(home, "git/sysmlv2-validator").getAbsolutePath())
        candidates.add("E:/_Documents/git/sysml-validator")
        for (String c : candidates) {
            File dir = new File(c)
            if (new File(dir, "validator-core").isDirectory()) {
                return dir
            }
        }
        throw new IllegalStateException("Validator repo not found in " + candidates +
            ". Set it first: System.setProperty('sysmlv2.validator.dir', '<path to sysmlv2-validator>')")
    }

    /** The Cameo install folder. */
    static File findInstall() {
        String property = System.getProperty("cameo.install.dir")
        if (property != null && !property.trim().isEmpty()) {
            return new File(property.trim())
        }
        try {   // the documented way, when the API offers it
            Class env = Class.forName("com.nomagic.magicdraw.core.ApplicationEnvironment")
            Object root = env.getMethod("getInstallRoot").invoke(null)
            if (root != null && new File(root.toString()).isDirectory()) {
                return new File(root.toString())
            }
        } catch (Throwable ignored) {
        }
        // fall back to where the application classes were loaded from: <install>/lib/md.jar
        File jar = new File(Application.class.getProtectionDomain().getCodeSource().getLocation().toURI())
        File dir = jar.isFile() ? jar.getParentFile() : jar
        while (dir != null && !new File(dir, "plugins").isDirectory()) {
            dir = dir.getParentFile()
        }
        if (dir == null) {
            throw new IllegalStateException("Cameo install folder not found. Set it first: " +
                "System.setProperty('cameo.install.dir', '<install folder>')")
        }
        return dir
    }

    /** Folder name for this release, e.g. 26xR2. */
    static String releaseName(File install) {
        String property = System.getProperty("cameo.release")
        if (property != null && !property.trim().isEmpty()) {
            return property.trim()
        }
        def m = (install.getName() =~ /(\d{2,4}x(?:[ _-]?R(?:efresh)?\d+)?)/)
        if (m.find()) {
            return m.group(1).replaceAll(/[ _-]?Refresh/, "R").replaceAll(/[ _-]/, "")
        }
        return install.getName().replaceAll(/[^A-Za-z0-9._-]+/, "_")
    }

    static boolean isLibraryText(String name) {
        String lower = name.toLowerCase()
        return SUFFIXES.any { lower.endsWith(it) }
    }

    static boolean skipped(Path relative) {
        for (Path part : relative) {
            if (SKIP_DIRS.contains(part.toString().toLowerCase())) {
                return true
            }
        }
        return false
    }

    static void run() {
        File repo = findRepo()
        File install = findInstall()
        String release = releaseName(install)
        File target = new File(repo, TARGET_SUBDIR + "/" + release)
        log("Cameo install: " + install)
        log("Writing to:    " + target)
        target.mkdirs()

        Path installPath = install.toPath()
        List<String> manifest = []
        int loose = 0, packed = 0, archives = 0
        Set<String> written = [] as Set

        Files.walk(installPath).withCloseable { stream ->
            stream.filter { Files.isRegularFile(it) }.forEach { Path file ->
                Path rel = installPath.relativize(file)
                if (skipped(rel.getParent() ?: Paths.get(""))) {
                    return
                }
                String name = file.getFileName().toString()
                String lower = name.toLowerCase()
                if (isLibraryText(name)) {
                    Path out = target.toPath().resolve(rel.toString())
                    Files.createDirectories(out.getParent())
                    Files.copy(file, out, StandardCopyOption.REPLACE_EXISTING)
                    written.add(rel.toString())
                    manifest.add(rel.toString() + "\t" + Files.size(file) + "\t" + file)
                    loose++
                } else if (lower.endsWith(".kpar") || lower.endsWith(".jar")) {
                    int found = 0
                    try {
                        new ZipFile(file.toFile()).withCloseable { ZipFile zip ->
                            for (ZipEntry entry : Collections.list(zip.entries())) {
                                if (entry.isDirectory() || !isLibraryText(entry.getName())) {
                                    continue
                                }
                                Path entryPath = Paths.get(entry.getName())
                                if (skipped(entryPath.getParent() ?: Paths.get(""))) {
                                    continue
                                }
                                // keep each archive's files apart: <archive name>/<entry path>
                                String archiveDir = name.replaceAll(/\.(kpar|jar)$/, "")
                                String relOut = archiveDir + "/" + entry.getName()
                                Path out = target.toPath().resolve(relOut)
                                Files.createDirectories(out.getParent())
                                zip.getInputStream(entry).withCloseable { input ->
                                    Files.copy(input, out, StandardCopyOption.REPLACE_EXISTING)
                                }
                                written.add(relOut)
                                manifest.add(relOut + "\t" + entry.getSize() + "\t" + file + "!/" + entry.getName())
                                found++
                            }
                        }
                    } catch (Exception e) {
                        log("Skipped unreadable archive " + rel + ": " + e.getMessage())
                    }
                    if (found > 0) {
                        archives++
                        packed += found
                    }
                }
            }
        }

        new File(target, "EXPORT_MANIFEST.txt").text =
            "# Libraries exported from " + install + " on " + new Date() + "\n" +
            "# relative path\tsize (bytes)\tsource\n" + manifest.sort().join("\n") + "\n"

        log("Exported " + (loose + packed) + " files: " + loose + " loose, " + packed + " from " + archives +
            " archives (.kpar/.jar).")
        if (loose + packed == 0) {
            log("No .sysml or .kerml files were found in the install. This Cameo release may keep its libraries " +
                "only inside its own model format; tell the validator maintainer so an export from an open " +
                "project can be added.")
        } else if (!written.any { it.contains("DassaultSystemes") }) {
            log("Note: no DassaultSystemes*.sysml files among them; the validator will keep using the " +
                "bundled CATIA_SysML Libraries/26xR2 folder for those.")
        }
    }
}

CameoLibraryExport.run()
