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
 * Finds KerML features that subset or redefine a simple name that no visible member of the owning type has.
 *
 * <p>KerML 7.3.2.3 (p. 28): "A type inherits all visible and protected memberships of the general types of its
 * owned specializations." A private member is neither, so it is not inherited, and a specializing type cannot name
 * it. The OMG Pilot Implementation 0.63.0 reports "Couldn't resolve reference to Feature" for:</p>
 * <pre>
 * classifier Grandma { private feature dentures; }
 * classifier Grandkid specializes Grandma {
 *     feature myTeeth redefines dentures;     // dentures is private in Grandma, so it is not inherited
 *     feature b redefines nosuch;             // nothing named nosuch anywhere
 * }
 * </pre>
 *
 * <p>The check is deliberately narrow, so it never reports a model the Pilot accepts. It looks only at simple
 * names (no {@code ::} and no dots) in {@code redefines}, {@code subsets} and {@code references} of a feature owned
 * directly by a type, and only when every name the Pilot could find is known:</p>
 * <ul>
 *   <li>the owning type and each of its general types are {@code type}, {@code classifier} or {@code datatype}
 *       declarations in the same file, whose only library generalizations are {@code Base::Anything} and
 *       {@code Base::DataValue} (which add just {@code self});</li>
 *   <li>none of those types and none of the enclosing namespaces has an import (other than {@code ScalarValues},
 *       which holds no features), and no enclosing namespace is itself a type.</li>
 * </ul>
 * <p>Any name declared in the owning type, inherited from a non-private member of a general type, or declared at any
 * level of the enclosing namespaces counts as found.</p>
 */
final class InheritedNameCheck {

    /** Library generalizations whose members are known: Base::Anything and Base::DataValue own only 'self'. */
    private static final Set<String> KNOWN_LIBRARY_SUPERS = Set.of(
        "Anything", "Base::Anything", "DataValue", "Base::DataValue");

    private static final Set<String> IMPLICIT_NAMES = Set.of("self");

    /** Imports that bring in no features. */
    private static final Set<String> HARMLESS_IMPORTS = Set.of(
        "ScalarValues::*", "ScalarValues::**", "ScalarValues");

    private enum Kind { NAMESPACE, TYPE, FEATURE, OTHER }

    private record Scope(Kind kind, String name, boolean simpleType) {
    }

    private record TypeDecl(List<String> enclosing, List<String> supers, boolean simple) {
    }

    private record Use(String feature, String owner, List<String> scope, String target, Token at) {
    }

    private InheritedNameCheck() {
    }

    /**
     * The features in a KerML parse tree that subset or redefine a name no visible member has.
     *
     * @param tree a parse tree of a .kerml file
     * @return one error per unresolvable target, at the target
     */
    static List<SyntaxError> check(ParseTree tree) {
        Map<String, TypeDecl> types = new HashMap<>();
        Map<String, Map<String, Boolean>> members = new HashMap<>();   // scope path -> name -> isPrivate
        Set<String> importing = new HashSet<>();                       // scope paths with a feature-bearing import
        Set<String> blocked = new HashSet<>();                         // scope paths this check cannot see into
        List<Use> uses = new ArrayList<>();
        Deque<Scope> stack = new ArrayDeque<>();
        Map<ParserRuleContext, Boolean> pushed = new HashMap<>();

        ParseTreeWalker.DEFAULT.walk(new SysMLv2ParserBaseListener() {
            @Override
            public void enterEveryRule(ParserRuleContext ctx) {
                List<String> enclosing = path(stack);
                String here = enclosing == null ? null : String.join("::", enclosing);

                if (ctx instanceof SysMLv2Parser.ImportDeclarationContext imp) {
                    if (here != null && !HARMLESS_IMPORTS.contains(imp.qualifiedNameWithWildcard().getText())) {
                        importing.add(here);
                    }
                    return;
                }
                // every name declared directly in this scope, with its visibility (more names = fewer reports)
                if (here != null) {
                    for (String n : declaredNames(ctx)) {
                        members.computeIfAbsent(here, k -> new HashMap<>()).merge(n, isPrivate(ctx), Boolean::logicalAnd);
                    }
                }

                Kind kind = kindOf(ctx);
                if (kind == null) {
                    return;
                }
                String name = nameOf(ctx);
                Scope owner = stack.peek();
                boolean simpleType = ctx instanceof SysMLv2Parser.TypeDefinitionContext
                    || ctx instanceof SysMLv2Parser.ClassifierDefinitionContext
                    || ctx instanceof SysMLv2Parser.DatatypeDefinitionContext;
                if (kind == Kind.TYPE && name != null && enclosing != null) {
                    List<String> supers = new ArrayList<>();
                    // metadata on the type ('#stop classifier S', '@StopMetadata;', 'metadata StopMetadata;') may be
                    // semantic metadata, which adds an implicit specialization (KerML 7.4.13, p. 69): not followed
                    boolean simple = simpleType && !annotated(ctx);
                    SysMLv2Parser.TypeRelationshipsContext rels =
                        ctx.getRuleContext(SysMLv2Parser.TypeRelationshipsContext.class, 0);
                    if (rels != null) {
                        for (SysMLv2Parser.TypeRelationshipContext rel : rels.typeRelationship()) {
                            if (rel.specializesClause() != null) {
                                supers.addAll(targets(rel.specializesClause()));
                            } else {
                                simple = false;   // conjugation, disjoining, unioning ...: not followed
                            }
                        }
                    }
                    types.put(join(enclosing, name), new TypeDecl(enclosing, supers, simple));
                }
                if (kind == Kind.FEATURE && owner != null && owner.kind() == Kind.TYPE && enclosing != null) {
                    if (ctx instanceof SysMLv2Parser.SimpleFeatureContext sf && sf.REDEFINES() != null) {
                        // 'feature redefines x' names no feature of its own
                        uses.add(new Use("this feature", here, enclosing, sf.qualifiedName().getText(),
                            sf.qualifiedName().getStart()));
                    }
                    SysMLv2Parser.FeatureRelationshipsContext rels =
                        ctx.getRuleContext(SysMLv2Parser.FeatureRelationshipsContext.class, 0);
                    if (rels != null) {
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
                                uses.add(new Use(name == null ? "this feature" : name, here, enclosing,
                                    target.getText(), target.getStart()));
                            }
                        }
                    }
                }
                if (kind == Kind.OTHER && here != null) {
                    blocked.add(here);
                }
                stack.push(new Scope(kind, name, simpleType));
                pushed.put(ctx, Boolean.TRUE);
            }

            @Override
            public void exitEveryRule(ParserRuleContext ctx) {
                if (pushed.remove(ctx) != null) {
                    stack.pop();
                }
            }
        }, tree);

        List<SyntaxError> errors = new ArrayList<>();
        for (Use use : uses) {
            String n = use.target();
            if (n.contains("::") || n.contains(".") || n.startsWith("'") || IMPLICIT_NAMES.contains(n)) {
                continue;
            }
            List<String> chain = chain(use.owner(), types);
            if (chain == null) {
                continue;
            }
            if (!enclosingKnown(use.scope(), types, importing, blocked) || chain.stream().anyMatch(importing::contains)) {
                continue;
            }
            if (has(members, use.owner(), n, true)) {
                continue;
            }
            String privateIn = null;
            boolean found = false;
            for (String t : chain.subList(1, chain.size())) {
                Map<String, Boolean> m = members.getOrDefault(t, Map.of());
                if (m.containsKey(n)) {
                    if (!m.get(n)) {
                        found = true;
                        break;
                    }
                    privateIn = privateIn == null ? t : privateIn;
                }
            }
            for (int i = 0; !found && i < use.scope().size(); i++) {   // the enclosing namespaces, owner excluded
                found = has(members, String.join("::", use.scope().subList(0, i)), n, true);
            }
            if (found) {
                continue;
            }
            Token at = use.at();
            String owner = simple(use.owner());
            String msg = privateIn != null
                ? "'" + n + "' is private in " + simple(privateIn) + ", so " + owner + " does not inherit it and '"
                    + use.feature() + "' cannot subset or redefine it. Make it protected or public in "
                    + simple(privateIn) + " (KerML 7.3.2.3: a type inherits only visible and protected memberships)"
                : "No feature named '" + n + "' is visible in " + owner + ", so '" + use.feature()
                    + "' cannot subset or redefine it (KerML 7.3.2.3: a type has its own and inherited memberships)";
            errors.add(new SyntaxError(at.getLine(), at.getCharPositionInLine(), msg, at.getText()));
        }
        return errors;
    }

    /** True when the type declaration carries a prefix annotation or owns a metadata feature in its body. */
    private static boolean annotated(ParserRuleContext type) {
        if (type.getParent() instanceof SysMLv2Parser.MemberContext m && m.prefixes() != null
            && (!m.prefixes().hashAnnotation().isEmpty() || !m.prefixes().metadataAnnotation().isEmpty())) {
            return true;
        }
        SysMLv2Parser.DefinitionBodyContext body = type.getRuleContext(SysMLv2Parser.DefinitionBodyContext.class, 0);
        return body != null && ownsMetadata(body, 0);
    }

    private static boolean ownsMetadata(ParseTree t, int depth) {
        if (t instanceof SysMLv2Parser.MetadataAnnotationContext || t instanceof SysMLv2Parser.MetadataUsageContext) {
            return true;
        }
        if (depth > 0 && t instanceof ParserRuleContext ctx && kindOf(ctx) != null) {
            return false;   // a nested type or feature: its metadata is its own
        }
        for (int i = 0; i < t.getChildCount(); i++) {
            if (ownsMetadata(t.getChild(i), depth + 1)) {
                return true;
            }
        }
        return false;
    }

    /** The owner and all its general types, owner first; null when any of them is not fully known. */
    private static List<String> chain(String owner, Map<String, TypeDecl> types) {
        List<String> out = new ArrayList<>();
        Deque<String> todo = new ArrayDeque<>();
        todo.add(owner);
        while (!todo.isEmpty()) {
            String t = todo.poll();
            if (out.contains(t)) {
                continue;
            }
            TypeDecl decl = types.get(t);
            if (decl == null || !decl.simple()) {
                return null;
            }
            out.add(t);
            for (String sup : decl.supers()) {
                if (sup.contains(".")) {
                    return null;
                }
                String resolved = resolve(sup, decl.enclosing(), types);
                if (resolved != null) {
                    todo.add(resolved);
                } else if (!KNOWN_LIBRARY_SUPERS.contains(sup)) {
                    return null;
                }
            }
        }
        return out;
    }

    /** True when no enclosing namespace of the owner imports features, is a type, or hides its contents. */
    private static boolean enclosingKnown(List<String> scope, Map<String, TypeDecl> types, Set<String> importing,
                                          Set<String> blocked) {
        for (int i = 0; i <= scope.size(); i++) {
            String p = String.join("::", scope.subList(0, i));
            if (importing.contains(p) || blocked.contains(p)) {
                return false;
            }
            if (i < scope.size() && i > 0 && types.containsKey(p)) {
                return false;
            }
        }
        return true;
    }

    private static boolean has(Map<String, Map<String, Boolean>> members, String scope, String name,
                               boolean anyVisibility) {
        Map<String, Boolean> m = members.get(scope);
        return m != null && m.containsKey(name) && (anyVisibility || !m.get(name));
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

    /** The names (and short names) a rule declares directly; aliases count too. */
    private static List<String> declaredNames(ParserRuleContext ctx) {
        List<String> out = new ArrayList<>();
        for (int i = 0; i < ctx.getChildCount(); i++) {
            ParseTree child = ctx.getChild(i);
            if (child instanceof SysMLv2Parser.DeclarationNameContext || child instanceof SysMLv2Parser.UsageNameContext
                || child instanceof SysMLv2Parser.AliasNameContext) {
                ParserRuleContext c = (ParserRuleContext) child;
                for (int j = 0; j < c.getChildCount(); j++) {
                    String text = c.getChild(j).getText();
                    if (c.getChild(j) instanceof SysMLv2Parser.ShortNameContext) {
                        text = text.replaceAll("^<|>$", "");
                    }
                    out.add(unquote(text));
                }
            } else if (child instanceof SysMLv2Parser.QualifiedNameContext q
                && (ctx instanceof SysMLv2Parser.PackageDeclarationContext
                    || ctx instanceof SysMLv2Parser.LibraryPackageDeclarationContext
                    || ctx instanceof SysMLv2Parser.NamespaceDeclarationContext)) {
                out.add(q.getText().split("::")[0]);
            }
        }
        return out;
    }

    /** True when the declaration's membership is marked private. */
    private static boolean isPrivate(ParserRuleContext ctx) {
        ParserRuleContext p = ctx;
        while (p != null && !(p instanceof SysMLv2Parser.NamespaceBodyElementContext)) {
            if (p != ctx && (p instanceof SysMLv2Parser.DefinitionBodyContext || p instanceof SysMLv2Parser.UsageBodyContext
                || p instanceof SysMLv2Parser.PackageBodyContext || p instanceof SysMLv2Parser.NamespaceBodyContext)) {
                return false;
            }
            p = p.getParent();
        }
        if (p == null) {
            return false;
        }
        SysMLv2Parser.VisibilityContext v = ((SysMLv2Parser.NamespaceBodyElementContext) p).visibility();
        return v != null && v.PRIVATE() != null;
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
            || ctx instanceof SysMLv2Parser.PrefixedFeatureDeclarationContext
            || ctx instanceof SysMLv2Parser.SimpleFeatureContext) {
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
        return Kind.OTHER;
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

    private static String nameOf(ParserRuleContext ctx) {
        if (ctx instanceof SysMLv2Parser.SimpleFeatureContext sf && sf.REDEFINES() != null) {
            return null;
        }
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

    private static List<String> path(Deque<Scope> stack) {
        List<String> names = new ArrayList<>();
        for (java.util.Iterator<Scope> it = stack.descendingIterator(); it.hasNext(); ) {
            Scope s = it.next();
            if (s.name() == null || s.kind() == Kind.OTHER || s.kind() == Kind.FEATURE) {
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
