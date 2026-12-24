package com.validator.semantic.index;

import java.util.List;

/**
 * A SysML connection, interface or allocation usage and the features it connects, written in the header
 * ({@code connect a to b}, {@code connect (a, b, c)}, {@code allocate a to b}) or as ends in the body
 * ({@code connection { end ::> a; end ::> b; }}). Kept for {@link ConnectorFeaturingChecker}.
 *
 * @param scope the namespace that owns the usage; the ends' references are resolved from here, not from the usage
 *        (KerML 8.2.3.5)
 * @param supertypes what the usage's header types, subsets or redefines, resolved from the scope
 * @param opaqueSupertypes true when one of them is not a plain qualified name
 * @param metadata the user-defined keywords in front of the usage ({@code #causation})
 * @param ends the connected features
 */
record ConnectedEnds(String scope, List<List<String>> supertypes, boolean opaqueSupertypes,
        List<List<String>> metadata, List<End> ends) {

    /**
     * A connected feature.
     *
     * @param first the first name of the chain ({@code a} in {@code a.b}), without quotes
     * @param text the chain as written
     * @param line line (1-based)
     * @param column column (0-based)
     */
    record End(String first, String text, int line, int column) {}
}
