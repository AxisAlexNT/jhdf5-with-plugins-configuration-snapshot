"""Run the chunk I/O contract against each supplied staged JNI library."""
import os
from pathlib import Path
import subprocess
import sys

kit = Path("chunk-io-test")
classpath = os.pathsep.join(map(str, [kit / "classes", kit / "*", Path("libs/prod/*")]))
for platform in sys.argv[1:]:
    directory = Path("libs/native/jhdf5", platform).resolve()
    library = next(p for p in directory.iterdir()
                   if p.name in {"jhdf5.dll", "libjhdf5.jnilib", "libjhdf5.so"})
    env = os.environ.copy()
    for key in ("PATH", "LD_LIBRARY_PATH", "DYLD_LIBRARY_PATH", "HDF5_PLUGIN_PATH"):
        env[key] = str(directory) + os.pathsep + env.get(key, "")
    variant = "avx2" if platform.endswith("-avx2") else "generic"
    suffix = ".exe" if os.name == "nt" else ""
    candidates = sorted(
        path for name in ("h5dump", "h5dump-shared")
        for path in Path("source/c/build").glob("**/bin/**/" + name + suffix)
        if path.is_file()
    )
    dump = next((p for p in candidates if variant in str(p)), None)
    if dump is None and candidates:
        dump = candidates[0]
    options = ["-Dhict.h5dump=" + str(dump.resolve())] if dump else []
    print(platform, "h5dump:", dump, flush=True)
    subprocess.run(["java", "-Dnative.libpath.jhdf5=" + str(library), *options, "-cp",
                    classpath, "org.junit.runner.JUnitCore", "ch.systemsx.cisd.hdf5.HictChunkIoTest"],
                   env=env, check=True)
