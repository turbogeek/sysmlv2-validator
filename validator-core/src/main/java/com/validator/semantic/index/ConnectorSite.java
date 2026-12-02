package com.validator.semantic.index;

import java.util.List;

/**
 * A connection or interface usage typed by a definition, with its connected features written as plain
 * feature chains: {@code interface power : PowerLink connect fridgeSide.power to wallSide.power;}.
 * Each written end reference-subsets the feature it names, so the type of the definition's end must
 * conform to the type of that feature (see {@link ConnectorEndChecker}).
 */
public final class ConnectorSite {

    private final List<String> typeSegments;
    private final boolean typeConjugated;
    private final List<List<String>> ends;
    private final List<String> endTexts;
    private final String scope;
    private final int line;
    private final int column;

    ConnectorSite(List<String> typeSegments, boolean typeConjugated, List<List<String>> ends, List<String> endTexts,
            String scope, int line, int column) {
        this.typeSegments = List.copyOf(typeSegments);
        this.typeConjugated = typeConjugated;
        this.ends = java.util.Collections.unmodifiableList(new java.util.ArrayList<>(ends));
        this.endTexts = List.copyOf(endTexts);
        this.scope = scope;
        this.line = line;
        this.column = column;
    }

    /** The connection or interface definition, as written. */
    public List<String> getTypeSegments() { return typeSegments; }
    public boolean isTypeConjugated() { return typeConjugated; }
    /** Each connected feature chain, one segment per '.' step; null for an end that is not a plain chain. */
    public List<List<String>> getEnds() { return ends; }
    public List<String> getEndTexts() { return endTexts; }
    /** The namespace that owns the usage: chains are resolved from here. */
    public String getScope() { return scope; }
    public int getLine() { return line; }
    public int getColumn() { return column; }
}
