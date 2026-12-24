package com.validator.semantic.index;

import com.validator.ErrorCodes;
import com.validator.ValidationError;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;

/**
 * Connector end type conformance. In {@code interface power : PowerLink connect fridgeSide.power to
 * wallSide.power;} each end of PowerLink reference-subsets the feature written at its position
 * (SysML v2 8.4.9 Connections semantics; KerML 8.3.3.3.9 ReferenceSubsetting). A subsetting feature's
 * types must specialize the subsetted feature's types (KerML 8.3.3.3.10 Subsetting: "the co-domain ... of the
 * subsettingFeature must specialize the co-domain of the subsettedFeature"). CATIA Magic reports a violation as
 * {@code validateReferenceSubsettingTypeConformance}.
 *
 * <p>The common mistake is a conjugated end, {@code end supply : ~PowerPort;}, connected to a port typed by the
 * original definition. A conjugated port definition is not a specialization of its original, and conjugating a
 * port definition does not conjugate the types of the ports nested in it: in a port typed {@code ~FridgePlug},
 * the nested {@code power} is still a {@code PowerPort}.</p>
 *
 * <p>Only definite violations are reported: a definition with as many owned ends as the usage connects, plain
 * feature chains that resolve, and either a conjugation mismatch or two local types neither of which can be a
 * specialization of the other. A general end that references a more specific port is fine: the end inherits
 * the referenced feature's type through the subsetting.</p>
 */
public final class ConnectorEndChecker {

    private static final int MAX_DEPTH = 32;

    private final ModelIndex index;

    public ConnectorEndChecker(ModelIndex index) {
        this.index = index;
    }

    /** A resolved type: the definition's qualified name and whether it is used conjugated ('~'). */
    private record TypeRef(String qualifiedName, boolean conjugated, String text) {
        String shown() {
            return (conjugated ? "~" : "") + text;
        }
    }

    /** All connector end checks of a file: type conformance and {@link ConnectorFeaturingChecker}. */
    public static List<ValidationError> check(ModelIndexBuilder.Result file, ModelIndex index, String filePath) {
        List<ValidationError> errors = check(file.getConnectors(), index, filePath);
        errors.addAll(ConnectorFeaturingChecker.check(file.getConnectedEnds(), index, filePath));
        return errors;
    }

    public static List<ValidationError> check(List<ConnectorSite> sites, ModelIndex index, String filePath) {
        return new ConnectorEndChecker(index).check(sites, filePath);
    }

    public List<ValidationError> check(List<ConnectorSite> sites, String filePath) {
        List<ValidationError> errors = new ArrayList<>();
        for (ConnectorSite site : sites) {
            checkSite(site, filePath, errors);
        }
        return errors;
    }

    private void checkSite(ConnectorSite site, String filePath, List<ValidationError> errors) {
        if (site.isTypeConjugated()) {
            return;
        }
        String definition = single(index.resolve(site.getTypeSegments(), site.getScope()));
        if (definition == null) {
            return;
        }
        List<IndexedElement> ends = new ArrayList<>();
        for (IndexedElement owned : index.ownedElements(definition)) {
            if ("EndUsage".equals(owned.kind) || isEndFeature(owned)) {
                ends.add(owned);
            }
        }
        if (ends.size() != site.getEnds().size()) {
            return;
        }
        for (int i = 0; i < ends.size(); i++) {
            List<String> chain = site.getEnds().get(i);
            if (chain == null) {
                continue;
            }
            IndexedElement end = ends.get(i);
            TypeRef endType = typeOf(end);
            String referenced = resolveChain(chain, site.getScope());
            if (endType == null || referenced == null) {
                continue;
            }
            TypeRef refType = typeOf(single(index.recordsOf(referenced)));
            if (refType == null || conforms(endType, refType)) {
                continue;
            }
            errors.add(new ValidationError.Builder()
                .filePath(filePath)
                .line(site.getLine())
                .column(site.getColumn())
                .message(message(site, definition, end, endType, site.getEndTexts().get(i), refType))
                .errorCode(ErrorCodes.SEMANTIC_CONNECTOR_END_TYPE_CONFORMANCE)
                .severity(ValidationError.Severity.ERROR)
                .build());
        }
    }

    private static boolean isEndFeature(IndexedElement e) {
        return e.kind != null && e.kind.startsWith("End");
    }

    /** True when the end's type may specialize the referenced feature's type; false only when it cannot. */
    private boolean conforms(TypeRef end, TypeRef ref) {
        if (end.conjugated != ref.conjugated) {
            // ~P is not a specialization of P, and P is not a specialization of ~P
            return false;
        }
        if (end.qualifiedName.equals(ref.qualifiedName)) {
            return true;
        }
        // Same conjugation: ~P relates to ~Q as P relates to Q. A general end may reference a more specific
        // feature (the end then also gets the referenced feature's type through the subsetting), and a
        // specific end may reference a general feature; only types that cannot overlap are reported.
        Boolean down = specializes(end.qualifiedName, ref.qualifiedName, new HashSet<>(), 0);
        if (down == null || down) {
            return true;
        }
        Boolean up = specializes(ref.qualifiedName, end.qualifiedName, new HashSet<>(), 0);
        return up == null || up;
    }

    /** Whether {@code type} specializes {@code general}; null when the index cannot tell. */
    private Boolean specializes(String type, String general, Set<String> seen, int depth) {
        if (type.equals(general)) {
            return true;
        }
        if (depth > MAX_DEPTH || !seen.add(type)) {
            return false;
        }
        List<IndexedElement> records = index.recordsOf(type);
        if (records.isEmpty() || !index.isLocal(type)) {
            return null;   // library types: their generalizations are not followed here
        }
        boolean unknown = false;
        for (IndexedElement record : records) {
            if (record.opaqueSupertypes) {
                unknown = true;
            }
            String owner = record.parentName == null ? "" : record.parentName;
            for (List<String> supertype : record.supertypes) {
                ModelIndex.Resolution r = index.resolve(supertype, owner);
                if (r.getStatus() != ModelIndex.Status.FOUND) {
                    unknown = true;
                    continue;
                }
                for (String target : r.getTargets()) {
                    Boolean s = specializes(target, general, seen, depth + 1);
                    if (s == null) {
                        unknown = true;
                    } else if (s) {
                        return true;
                    }
                }
            }
        }
        return unknown ? null : false;
    }

    /** The feature a chain names: the first name from the scope outwards, then members through the types. */
    private String resolveChain(List<String> chain, String scope) {
        String current = single(index.resolve(List.of(chain.get(0)), scope));
        for (int i = 1; current != null && i < chain.size(); i++) {
            current = single(index.resolveFeature(current, chain.get(i)));
        }
        return current;
    }

    /** The single type of a feature, resolved from its owner; null if it has none, several, or unresolved. */
    private TypeRef typeOf(IndexedElement feature) {
        if (feature == null || feature.typeText == null || feature.typeText.contains(",")) {
            return null;
        }
        String text = feature.typeText.trim();
        boolean conjugated = text.startsWith("~");
        String name = conjugated ? text.substring(1) : text;
        String owner = feature.parentName == null ? "" : feature.parentName;
        String qualified = single(index.resolve(List.of(name.split("::")), owner));
        return qualified == null ? null : new TypeRef(qualified, conjugated, name);
    }

    private static String single(ModelIndex.Resolution r) {
        if (r == null || r.getStatus() != ModelIndex.Status.FOUND || r.getTargets().size() != 1) {
            return null;
        }
        return r.getTargets().iterator().next();
    }

    private static IndexedElement single(List<IndexedElement> records) {
        return records.size() == 1 ? records.get(0) : null;
    }

    private static String message(ConnectorSite site, String definition, IndexedElement end, TypeRef endType,
            String endText, TypeRef refType) {
        String def = String.join("::", site.getTypeSegments());
        String hint;
        if (endType.conjugated && !refType.conjugated) {
            hint = " A conjugated port definition is not a specialization of its original, and a port nested in a"
                + " conjugated port keeps its original type. Type the nested port '~" + refType.text
                + "' (for example in an explicit mirror port definition), or type the end '" + refType.text + "'.";
        } else if (!endType.conjugated && refType.conjugated) {
            hint = " '" + refType.shown() + "' is not a specialization of '" + endType.text
                + "'. Type the end '" + refType.shown() + "', or connect a port typed '" + endType.text + "'.";
        } else {
            hint = " Neither type specializes the other.";
        }
        return String.format("Connector end '%s' of '%s' (typed '%s') cannot reference '%s' (typed '%s'): the end's"
            + " type must conform to the referenced feature's type.%s",
            end.effectiveName(), def, endType.shown(), endText, refType.shown(), hint);
    }
}
