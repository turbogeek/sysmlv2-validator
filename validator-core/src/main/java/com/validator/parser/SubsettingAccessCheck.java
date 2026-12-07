package com.validator.parser;

import com.validator.parser.SysMLv2ParserFacade.SyntaxError;
import org.antlr.v4.runtime.ParserRuleContext;
import org.antlr.v4.runtime.Token;
import org.antlr.v4.runtime.tree.ParseTree;
import org.antlr.v4.runtime.tree.ParseTreeWalker;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Deque;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * Finds KerML features that subset or redefine a feature they cannot access.
 *
 * <p>KerML 8.3.3.3.10 Subsetting, constraint {@code validateSubsettingFeaturingTypes} (p. 178): "The
 * subsettedFeature must be accessible by the subsettingFeature", that is
 * {@code subsettingFeature.canAccess(subsettedFeature)}. A feature declared inside a type is featured by that
 * type, so only a feature of that type, of a specialization of it, or of a feature typed by it can subset or
 * redefine it. The OMG Pilot Implementation 0.63.0 reports "Must be an accessible feature (use dot notation for
 * nesting)" for:</p>
 * <pre>
 * package P1 { classifier T { feature f; } }
 * package P2 { feature g redefines P1::T::f; }                       // g is in a package, not in T
 * package P3 { classifier O { feature g redefines P1::T::f; } }      // O does not specialize T
 * </pre>
 *
 * <p>The check is deliberately narrow, so it never reports a model the Pilot accepts. It only looks at targets
 * written as qualified names ({@code A::B::f}, not dot chains), declared in the same file, inside a type. It reports
 * the subsetting feature when it is owned by a package or namespace, or by a type whose whole specialization
 * chain is known (declared in the file, or in a KerML library package) and never reaches the target's type.
 * Features nested in other features are not checked: their featuring comes from typing, which this check does not
 * resolve, and features with {@code featured by} are skipped because they name their featuring types.</p>
 */
final class SubsettingAccessCheck {

    /** Kernel and Systems library packages: a type that specializes one of these cannot reach a user type. */
    private static final Set<String> LIBRARY_PACKAGES = Set.of(
        "Base", "ScalarValues", "Occurrences", "Objects", "Links", "Performances", "Transfers", "Clocks",
        "Observation", "Triggers", "SpatialFrames", "Metaobjects", "KerML", "Collections", "BaseFunctions",
        "DataFunctions", "ScalarFunctions", "BooleanFunctions", "IntegerFunctions", "NaturalFunctions",
        "RationalFunctions", "RealFunctions", "ComplexFunctions", "StringFunctions", "TrigFunctions",
        "SequenceFunctions", "CollectionFunctions", "ControlFunctions", "OccurrenceFunctions", "VectorFunctions",
        "VectorValues", "ControlPerformances", "StatePerformances", "TransitionPerformances",
        "FeatureReferencingPerformances");

    private enum Kind { NAMESPACE, TYPE, FEATURE, OTHER }

    /** One level of nesting: what kind of element it is and its name (null when anonymous). */
    private record Scope(Kind kind, String name) {
    }

    private record TypeDecl(List<String> enclosing, List<String> supers, boolean unknownSupers) {
    }

    private record Use(String feature, Kind ownerKind, String owner, List<String> scope, String target, Token at,
                       boolean reference) {
    }

    /** The feature whose value expression is being walked, and where that feature is declared. */
    private record ValueOwner(String feature, Kind ownerKind, String owner, List<String> scope) {
    }

    private SubsettingAccessCheck() {
    }

    /**
     * The features in a KerML parse tree that subset or redefine an inaccessible feature.
     *
     * @param tree a parse tree of a .kerml file
     * @return one error per inaccessible target, at the target
     */
    static List<SyntaxError> check(ParseTree tree) {
        Map<String, TypeDecl> types = new HashMap<>();
        Map<String, String> nestedFeatures = new HashMap<>();   // feature path -> owning type path
        List<Use> uses = new ArrayList<>();
        Deque<Scope> stack = new ArrayDeque<>();
        Map<ParserRuleContext, Boolean> pushed = new HashMap<>();
        Deque<ValueOwner> features = new ArrayDeque<>();      // innermost feature first (null entries: not checked)
        Deque<ValueOwner> values = new ArrayDeque<>();        // value expressions being walked
        Map<ParserRuleContext, Boolean> featurePushed = new HashMap<>();
        Map<ParserRuleContext, Boolean> valuePushed = new HashMap<>();

        ParseTreeWalker.DEFAULT.walk(new SysMLv2ParserBaseListener() {
            @Override
            public void enterEveryRule(ParserRuleContext ctx) {
                if (ctx instanceof SysMLv2Parser.ReturnFeatureContext
                    || ctx instanceof SysMLv2Parser.InParameterContext
                    || ctx instanceof SysMLv2Parser.OutParameterContext
                    || ctx instanceof SysMLv2Parser.InoutParameterContext) {
                    // a parameter or result is a feature of the behavior or function that declares it
                    List<String> enclosing = path(stack);
                    Scope owner = stack.peek();
                    SysMLv2Parser.UsageNameContext un = ctx.getRuleContext(SysMLv2Parser.UsageNameContext.class, 0);
                    String pname = un != null && un.name() != null ? unquote(un.name().getText()) : "the result";
                    features.push(new ValueOwner(pname, owner == null ? Kind.NAMESPACE : owner.kind(),
                        enclosing == null ? null : String.join("::", enclosing), enclosing));
                    featurePushed.put(ctx, Boolean.TRUE);
                }
                if ((ctx instanceof SysMLv2Parser.ValueInitContext
                    || ctx instanceof SysMLv2Parser.ParameterValueInitContext) && !features.isEmpty()) {
                    values.push(features.peek());
                    valuePushed.put(ctx, Boolean.TRUE);
                }
                if (ctx instanceof SysMLv2Parser.NameExpressionContext ne && !values.isEmpty()) {
                    ValueOwner v = values.peek();
                    if (v.scope() != null) {
                        uses.add(new Use(v.feature(), v.ownerKind(), v.owner(), v.scope(),
                            ne.qualifiedName().getText(), ne.getStart(), true));
                    }
                }
                Kind kind = kindOf(ctx);
                if (kind == null) {
                    return;
                }
                List<String> enclosing = path(stack);
                String name = nameOf(ctx);
                Scope owner = stack.peek();
                Kind ownerKind = owner == null ? Kind.NAMESPACE : owner.kind();
                if (kind == Kind.TYPE && name != null && enclosing != null) {
                    List<String> supers = new ArrayList<>();
                    boolean unknown = false;
                    SysMLv2Parser.TypeRelationshipsContext rels =
                        ctx.getRuleContext(SysMLv2Parser.TypeRelationshipsContext.class, 0);
                    if (rels != null) {
                        for (SysMLv2Parser.TypeRelationshipContext rel : rels.typeRelationship()) {
                            if (rel.specializesClause() != null) {
                                supers.addAll(targets(rel.specializesClause()));
                            } else if (rel.conjugatesClause() != null) {
                                unknown = true;
                            }
                        }
                    }
                    types.put(join(enclosing, name), new TypeDecl(enclosing, supers, unknown));
                }
                if (kind == Kind.FEATURE) {
                    // a value expression is checked like a subsetting: the features it names must be accessible
                    features.push(new ValueOwner(name == null ? "this feature" : name, ownerKind,
                        enclosing == null ? null : String.join("::", enclosing), enclosing));
                    featurePushed.put(ctx, Boolean.TRUE);
                    String ownerPath = enclosing == null ? null : String.join("::", enclosing);
                    if (ownerKind == Kind.TYPE && name != null && enclosing != null) {
                        nestedFeatures.put(join(enclosing, name), ownerPath);
                    }
                    SysMLv2Parser.FeatureRelationshipsContext rels =
                        ctx.getRuleContext(SysMLv2Parser.FeatureRelationshipsContext.class, 0);
                    // 'featured by' sets the featuring types explicitly; this check does not follow them
                    boolean featuredBy = rels != null && rels.featureRelationship().stream()
                        .anyMatch(r -> r.FEATURED_BY() != null);
                    if (rels != null && enclosing != null && !featuredBy) {
                        for (SysMLv2Parser.FeatureRelationshipContext rel : rels.featureRelationship()) {
                            SysMLv2Parser.TypeRelationshipContext tr = rel.typeRelationship();
                            if (tr == null) {
                                continue;
                            }
                            ParserRuleContext clause = tr.redefinesClause() != null ? tr.redefinesClause()
                                : tr.subsetsClause() != null ? tr.subsetsClause()
                                : tr.referencesClause();
                            if (clause == null) {
                                continue;
                            }
                            for (ParserRuleContext target : targetContexts(clause)) {
                                uses.add(new Use(name == null ? "this feature" : name, ownerKind, ownerPath,
                                    enclosing, target.getText(), target.getStart(), false));
                            }
                        }
                    }
                }
                stack.push(new Scope(kind, name));
                pushed.put(ctx, Boolean.TRUE);
            }

            @Override
            public void exitEveryRule(ParserRuleContext ctx) {
                if (valuePushed.remove(ctx) != null) {
                    values.pop();
                }
                if (featurePushed.remove(ctx) != null) {
                    features.pop();
                }
                if (pushed.remove(ctx) != null) {
                    stack.pop();
                }
            }
        }, tree);

        List<SyntaxError> errors = new ArrayList<>();
        for (Use use : uses) {
            if (!use.target().contains("::") || use.target().contains(".")) {
                continue;
            }
            String targetPath = resolve(use.target(), use.scope(), nestedFeatures);
            if (targetPath == null) {
                continue;
            }
            String targetType = nestedFeatures.get(targetPath);
            boolean inaccessible;
            if (use.ownerKind() == Kind.NAMESPACE) {
                inaccessible = true;
            } else if (use.ownerKind() == Kind.TYPE) {
                inaccessible = !reaches(use.owner(), targetType, types);
            } else {
                inaccessible = false;
            }
            if (inaccessible) {
                String where = use.ownerKind() == Kind.NAMESPACE
                    ? "it is declared in a package or namespace, not in a type"
                    : "its type " + simple(use.owner()) + " does not specialize " + simple(targetType);
                Token at = use.at();
                if (use.reference()) {
                    errors.add(new SyntaxError(at.getLine(), at.getCharPositionInLine(),
                        "'" + use.target() + "' is a feature of " + simple(targetType) + ", so the value of '"
                            + use.feature() + "' cannot name it: " + where + ". Reach it through a feature typed by "
                            + simple(targetType) + " with dot notation (t." + simple(use.target()) + "), or declare '"
                            + use.feature() + "' inside " + simple(targetType) + " or a specialization of it "
                            + "(KerML 8.3.3.3.10: a referenced feature must be accessible; Pilot "
                            + "validateConnectorTypeFeaturing)",
                        at.getText()));
                    continue;
                }
                errors.add(new SyntaxError(at.getLine(), at.getCharPositionInLine(),
                    "'" + use.target() + "' is a feature of " + simple(targetType) + ", so '" + use.feature()
                        + "' cannot subset or redefine it: " + where + ". Declare '" + use.feature() + "' inside "
                        + simple(targetType) + " or a specialization of it (KerML 8.3.3.3.10, "
                        + "validateSubsettingFeaturingTypes: the subsetted feature must be accessible)",
                    at.getText()));
            }
        }
        return errors;
    }

    /** True when type {@code from} is {@code to} or specializes it, or when its specializations cannot be known. */
    private static boolean reaches(String from, String to, Map<String, TypeDecl> types) {
        Deque<String> todo = new ArrayDeque<>();
        Set<String> seen = new HashSet<>();
        todo.push(from);
        while (!todo.isEmpty()) {
            String t = todo.pop();
            if (t.equals(to)) {
                return true;
            }
            if (!seen.add(t)) {
                continue;
            }
            TypeDecl decl = types.get(t);
            if (decl == null || decl.unknownSupers()) {
                return true;
            }
            for (String sup : decl.supers()) {
                if (sup.contains(".")) {
                    return true;
                }
                String resolved = resolve(sup, decl.enclosing(), types);
                if (resolved != null) {
                    todo.push(resolved);
                } else if (!isLibrary(sup)) {
                    return true;   // declared somewhere this check cannot see
                }
            }
        }
        return false;
    }

    private static boolean isLibrary(String name) {
        int i = name.indexOf("::");
        return i > 0 && LIBRARY_PACKAGES.contains(name.substring(0, i));
    }

    /** Resolves a name the way an enclosing scope would see it: innermost namespace first, then outward. */
    private static String resolve(String name, List<String> scope, Map<String, ?> declared) {
        String n = name.startsWith("$::") ? name.substring(3) : name;
        for (int i = scope.size(); i >= 0; i--) {
            String candidate = i == 0 ? n : String.join("::", scope.subList(0, i)) + "::" + n;
            if (declared.containsKey(candidate)) {
                return candidate;
            }
        }
        return null;
    }

    private static Kind kindOf(ParserRuleContext ctx) {
        if (ctx instanceof SysMLv2Parser.PackageDeclarationContext
            || ctx instanceof SysMLv2Parser.LibraryPackageDeclarationContext
            || ctx instanceof SysMLv2Parser.NamespaceDeclarationContext) {
            return Kind.NAMESPACE;
        }
        if (ctx instanceof SysMLv2Parser.TypeDefinitionContext
            || ctx instanceof SysMLv2Parser.ClassifierDefinitionContext
            || ctx instanceof SysMLv2Parser.DatatypeDefinitionContext
            || ctx instanceof SysMLv2Parser.ClassDefinitionContext
            || ctx instanceof SysMLv2Parser.StructDefinitionContext
            || ctx instanceof SysMLv2Parser.AssocDefinitionContext
            || ctx instanceof SysMLv2Parser.BehaviorDefinitionContext
            || ctx instanceof SysMLv2Parser.FunctionDefinitionContext
            || ctx instanceof SysMLv2Parser.PredicateDefinitionContext
            || ctx instanceof SysMLv2Parser.InteractionDefinitionContext
            || ctx instanceof SysMLv2Parser.MetaclassDefinitionContext) {
            return Kind.TYPE;
        }
        if (ctx instanceof SysMLv2Parser.FeatureDefinitionContext
            || ctx instanceof SysMLv2Parser.ImplicitFeatureDeclarationContext
            || ctx instanceof SysMLv2Parser.PrefixedFeatureDeclarationContext) {
            return Kind.FEATURE;
        }
        if (ctx instanceof SysMLv2Parser.DefinitionBodyContext
            || ctx instanceof SysMLv2Parser.PackageBodyContext
            || ctx instanceof SysMLv2Parser.NamespaceBodyContext
            || ctx instanceof SysMLv2Parser.NamespaceBodyElementContext
            || ctx instanceof SysMLv2Parser.DefinitionBodyElementContext
            || ctx instanceof SysMLv2Parser.MemberContext
            || ctx instanceof SysMLv2Parser.UsageBodyContext
            || !(hasBody(ctx))) {
            return null;
        }
        return Kind.OTHER;   // any other element with a body: nothing inside it is checked
    }

    private static boolean hasBody(ParserRuleContext ctx) {
        for (int i = 0; i < ctx.getChildCount(); i++) {
            ParseTree child = ctx.getChild(i);
            if (child instanceof SysMLv2Parser.DefinitionBodyContext || child instanceof SysMLv2Parser.UsageBodyContext
                || child instanceof SysMLv2Parser.PackageBodyContext
                || child instanceof SysMLv2Parser.NamespaceBodyContext) {
                return true;
            }
        }
        return false;
    }

    /** The declared name of a package, namespace, type or feature, or null when it has none. */
    private static String nameOf(ParserRuleContext ctx) {
        for (int i = 0; i < ctx.getChildCount(); i++) {
            ParseTree child = ctx.getChild(i);
            if (child instanceof SysMLv2Parser.QualifiedNameContext q) {
                return q.getText();
            }
            if (child instanceof SysMLv2Parser.DeclarationNameContext d) {
                return d.name() != null ? unquote(d.name().getText()) : null;
            }
            if (child instanceof SysMLv2Parser.UsageNameContext u) {
                return u.name() != null ? unquote(u.name().getText()) : null;
            }
        }
        return null;
    }

    private static String unquote(String name) {
        return name.length() > 1 && name.startsWith("'") && name.endsWith("'")
            ? name.substring(1, name.length() - 1) : name;
    }

    /** The path of names of the enclosing scopes, or null when one of them is anonymous or not a namespace. */
    private static List<String> path(Deque<Scope> stack) {
        List<String> names = new ArrayList<>();
        for (java.util.Iterator<Scope> it = stack.descendingIterator(); it.hasNext(); ) {
            Scope s = it.next();
            if (s.name() == null || s.kind() == Kind.OTHER) {
                return null;
            }
            for (String part : s.name().split("::")) {
                names.add(part);
            }
        }
        return names;
    }

    private static String join(List<String> enclosing, String name) {
        return enclosing.isEmpty() ? name : String.join("::", enclosing) + "::" + name;
    }

    private static String simple(String path) {
        int i = path.lastIndexOf("::");
        return i < 0 ? path : path.substring(i + 2);
    }

    private static List<ParserRuleContext> targetContexts(ParserRuleContext clause) {
        List<ParserRuleContext> out = new ArrayList<>();
        for (int i = 0; i < clause.getChildCount(); i++) {
            ParseTree child = clause.getChild(i);
            if (child instanceof SysMLv2Parser.QualifiedNameContext || child instanceof SysMLv2Parser.FeatureChainContext) {
                out.add((ParserRuleContext) child);
            }
        }
        return out;
    }

    private static List<String> targets(ParserRuleContext clause) {
        List<String> out = new ArrayList<>();
        for (ParserRuleContext c : targetContexts(clause)) {
            out.add(c.getText());
        }
        return out;
    }
}
