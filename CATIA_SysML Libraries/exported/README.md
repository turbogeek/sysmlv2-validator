# Libraries exported from your Cameo install (local only)

This folder holds the SysML v2 and KerML libraries copied out of a local CATIA Magic / Cameo install, one folder per
release (for example `26xR2/`). Everything here except this README is git-ignored: the files belong to Dassault
Systemes and must not be pushed to the public repository.

## Fill it

1. In CATIA Magic / Cameo, open Tools > Macros (or the Groovy console) and run
   `utilityScripts/export-cameo-libraries.groovy`.
2. If the repo is not in `~/Documents/GitHub/sysmlv2-validator`, first run
   `System.setProperty('sysmlv2.validator.dir', '<path to the repo>')` in the console.
3. The script writes `<release>/` here, with `EXPORT_MANIFEST.txt` listing where every file came from.

Run it again after each Cameo update. A new release gets its own folder.

## How the validator uses it

When no library path is configured (no `-Dsysml.library.path`, `SYSML_LIBRARY_PATH` or `validator.properties`),
the validator loads the newest release folder here as its library path. If that export also contains the
`DassaultSystemes*.sysml` libraries, the bundled `../26xR2` copies are not loaded a second time.
An explicitly configured library path always wins.
