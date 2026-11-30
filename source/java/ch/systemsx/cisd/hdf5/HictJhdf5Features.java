package ch.systemsx.cisd.hdf5;

import java.util.Collections;
import java.util.Set;

/** Identifies extensions available in this build of JHDF5. */
public final class HictJhdf5Features
{
    public static final String VERSION = "19.04.1-hict.2";
    public static final Set<String> FEATURES = Collections.singleton("chunk-io-v1");

    private HictJhdf5Features() {}
}
