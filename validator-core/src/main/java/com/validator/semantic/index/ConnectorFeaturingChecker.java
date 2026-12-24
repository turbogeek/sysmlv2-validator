package com.validator.semantic.index;

import com.validator.ErrorCodes;
import com.validator.ValidationError;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * Connections to composite actions of the same owner: {@code part def Well { action a; action b; connect a to b; }}.
 *
 * <p>KerML {@code checkConnectorTypeFeaturing} (8.3.4.5.3) requires every related feature of a connector to be
 * featured within each featuringType of the connector. In SysML most usages owned by an occurrence may vary over
 * time and are therefore featured by the <em>snapshots</em> of the owner (KerML
 * {@code checkFeatureFeatureMembershipTypeFeaturing}); that includes connections, interfaces and allocations. A
 * composite action does not vary ({@code deriveUsageMayTimeVary}, SysML v2 8.3.6.4 and 8.4.2.2), so it is
 * featured by the owner itself, and Feature::isFeaturedWithin does not hold for the owner's snapshots. No implied
 * TypeFeaturing can repair it, since the connector has an owningType (KerML 8.4.4.1). The Pilot Implementation
 * reports "Must be an accessible feature (use dot notation for nesting)" (validateConnectorTypeFeaturing).</p>
 *
 * <p>A message or flow is an action too: a FlowUsage is an ActionUsage that specializes Flows::messages, which
 * subsets Actions::actions (SysML v2 8.3.16.3, checkFlowUsageSpecialization).</p>
 *
 * <p>Bindings and successions do not vary either, and flows are composite actions, so they may connect actions.
 * So may a connection that is a {@code HappensLink} or {@code SelfLink}.</p>
 *
 * <p>Only definite violations are reported: the end starts with a composite action that the connection's owner
 * declares or inherits, and nothing about the connection is unresolved. Ends in other nesting levels are not
 * checked.</p>
 */
final class ConnectorFeaturingChecker {

    private static final int MAX_DEPTH = 32;

    /** Links that never vary over time (SysML deriveUsageMayTimeVary). */
    private static final Set<String> TIMELESS_LINKS = Set.of("Links::SelfLink", "Occurrences::HappensLink");

    /** Definitions and usages that specialize Occurrences::Occurrence, without the Definition/Usage suffix. */
    private static final Set<String> OCCURRENCE_KINDS = Set.of(
        "Occurrence", "Individual", "Item", "Part", "Connection", "Interface", "Allocation", "Action", "State", "Calc",
        "Constraint", "Requirement", "Concern", "Case", "Analysis", "UseCase", "Verification", "View", "Viewpoint",
        "Rendering", "Perform", "Exhibit", "Include");

    private final ModelIndex index;

    private ConnectorFeaturingChecker(ModelIndex index) {
        this.index = index;
    }

    static List<ValidationError> check(List<ConnectedEnds> connections, ModelIndex index, String filePath) {
        ConnectorFeaturingChecker checker = new ConnectorFeaturingChecker(index);
        List<ValidationError> errors = new ArrayList<>();
        for (ConnectedEnds connection : connections) {
            checker.check(connection, filePath, errors);
        }
        return errors;
    }

    private void check(ConnectedEnds connection, String filePath, List<ValidationError> errors) {
        if (!isOccurrence(connection.scope())) {
            return;
        }
        Map<ConnectedEnds.End, IndexedElement> violations = new LinkedHashMap<>();
        for (ConnectedEnds.End end : connection.ends()) {
            IndexedElement action = compositeAction(connection.scope(), end.first());
            if (action != null) {
                violations.put(end, action);
            }
        }
        if (violations.isEmpty() || !mayTimeVary(connection)) {
            return;
        }
        violations.forEach((end, action) ->
            errors.add(new ValidationError.Builder()
                .filePath(filePath)
                .line(end.line())
                .column(end.column())
                .message(message(end, action))
                .errorCode(ErrorCodes.SEMANTIC_CONNECTOR_TYPE_FEATURING)
                .severity(ValidationError.Severity.ERROR)
                .build()));
    }

    private boolean isOccurrence(String namespace) {
        List<IndexedElement> records = index.recordsOf(namespace);
        if (records.isEmpty()) {
            return false;
        }
        for (IndexedElement record : records) {
            String kind = record.kind == null ? "" : record.kind.replaceFirst("(Definition|Usage)$", "");
            if (!OCCURRENCE_KINDS.contains(kind)) {
                return false;
            }
        }
        return true;
    }

    /** The composite action that a name means as an owned or inherited member; null for another or when not certain. */
    private IndexedElement compositeAction(String namespace, String name) {
        List<IndexedElement> members = new ArrayList<>();
        if (!findMembers(namespace, name, members, new HashSet<>(), 0) || members.isEmpty()) {
            return null;
        }
        for (IndexedElement member : members) {
            if (!member.compositeAction || !member.redeclarations.isEmpty()) {
                return null;
            }
        }
        return members.get(0);
    }

    /**
     * The nearest features with an effective name, following the generals. An unnamed redefinition counts:
     * {@code :>> a;} makes a referential {@code a} of an inherited {@code action a}.
     *
     * @return false when a general that could own the name does not resolve
     */
    private boolean findMembers(String namespace, String name, List<IndexedElement> found, Set<String> seen,
            int depth) {
        if (depth > MAX_DEPTH) {
            return false;
        }
        if (!seen.add(namespace)) {
            return true;
        }
        boolean owned = false;
        for (IndexedElement member : index.ownedElements(namespace)) {
            if (name.equals(member.effectiveName()) || name.equals(member.shortName)) {
                found.add(member);
                owned = true;
            }
        }
        if (owned) {
            return true;
        }
        for (IndexedElement record : index.recordsOf(namespace)) {
            Set<String> generals = generals(record);
            if (generals == null) {
                return false;
            }
            for (String general : generals) {
                if (!findMembers(general, name, found, seen, depth + 1)) {
                    return false;
                }
            }
        }
        return true;
    }

    /** False when the connection is a link that does not vary, or when that is not known. */
    private boolean mayTimeVary(ConnectedEnds connection) {
        for (List<String> keyword : connection.metadata()) {
            ModelIndex.Resolution r = index.resolve(keyword, connection.scope());
            if (r.getStatus() != ModelIndex.Status.FOUND) {
                return false;
            }
            for (String definition : r.getTargets()) {
                // The model's own semantic metadata: its baseType gives the connection a type not followed here
                if (index.isLocal(definition)
                        && index.resolveFeature(definition, "baseType").getStatus() != ModelIndex.Status.NOT_FOUND) {
                    return false;
                }
            }
        }
        Set<String> generals = connection.opaqueSupertypes() ? null
            : resolveAll(connection.supertypes(), connection.scope());
        if (generals == null) {
            return false;
        }
        for (String general : generals) {
            if (!neverTimeless(general, new HashSet<>(), 0)) {
                return false;
            }
        }
        return true;
    }

    private boolean neverTimeless(String type, Set<String> seen, int depth) {
        if (TIMELESS_LINKS.contains(type) || depth > MAX_DEPTH) {
            return false;
        }
        if (!seen.add(type)) {
            return true;
        }
        for (IndexedElement record : index.recordsOf(type)) {
            Set<String> generals = generals(record);
            if (generals == null) {
                return false;
            }
            for (String general : generals) {
                if (!neverTimeless(general, seen, depth + 1)) {
                    return false;
                }
            }
        }
        return true;
    }

    private Set<String> generals(IndexedElement record) {
        return record.opaqueSupertypes ? null
            : resolveAll(record.supertypes, record.parentName == null ? "" : record.parentName);
    }

    /** What the names resolve to, or null when one does not resolve. */
    private Set<String> resolveAll(List<List<String>> names, String scope) {
        Set<String> targets = new LinkedHashSet<>();
        for (List<String> name : names) {
            ModelIndex.Resolution r = index.resolve(name, scope);
            if (r.getStatus() != ModelIndex.Status.FOUND) {
                return null;
            }
            targets.addAll(r.getTargets());
        }
        return targets;
    }

    private static String message(ConnectedEnds.End end, IndexedElement action) {
        boolean flow = Set.of("MessageUsage", "FlowConnectionUsage", "SuccessionUsage").contains(action.kind);
        String name = end.first().matches("[A-Za-z_]\\w*") ? end.first() : "'" + end.first() + "'";
        String ref = end.first().matches("[A-Za-z_]\\w*") ? end.first() + "Ref" : "'" + end.first() + " ref'";
        return String.format("Connection end '%s' is not accessible: '%s' is a %s, which belongs to its"
            + " owner as a whole, but the connection may vary over time, so it belongs to the owner's snapshots (KerML"
            + " checkConnectorTypeFeaturing). Connect a reference to the action ('ref action %s :> %s;'), or %s",
            end.text(), end.first(), flow ? "message or flow and so a composite action" : "composite action", ref, name,
            flow ? "connect the events at its ends."
                : "declare an 'event occurrence' instead of the action. To order actions or pass items between them,"
                    + " use a succession or a flow.");
    }
}
