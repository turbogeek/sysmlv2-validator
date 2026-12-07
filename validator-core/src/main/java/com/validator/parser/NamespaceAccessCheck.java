package com.validator.parser;

import com.validator.parser.SysMLv2ParserFacade.SyntaxError;
import org.antlr.v4.runtime.ParserRuleContext;
import org.antlr.v4.runtime.Token;
import org.antlr.v4.runtime.tree.ParseTree;
import org.antlr.v4.runtime.tree.ParseTreeWalker;
import org.antlr.v4.runtime.tree.TerminalNode;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.IdentityHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * Finds KerML qualified names that reach a member a package does not make visible, and public imports at the top
 * level of a file.
 *
 * <p>KerML 7.2.5.2 (p. 22): "If the membership is public (the default), then it is visible outside of the
 * namespace. If it is private, then it is not visible." KerML 7.2.5.4 (p. 25): "If the import is private ... then
 * the imported memberships become private relative to the importing namespace." And: "an import owned by a root
 * namespace is required to be private". The OMG Pilot Implementation 0.63.0 reports:</p>
 * <pre>
 * package Oak { private feature diary : Kid; }
 * feature peek : Kid = Oak::diary;           // Couldn't resolve reference to Element 'Oak::diary'
 * package Hall { private import Elm::*; }
 * feature b : Kid = Hall::ann;               // Couldn't resolve reference to Element 'Hall::ann'
 * public import ScalarValues::*;             // at the top level: Top level import must be private
 * </pre>
 * <p>The Pilot applies this to a qualified name even inside the namespace that owns the private member
 * ({@code package Oak { private feature diary; feature peek = Oak::diary; }} is rejected too); only the plain
 * name {@code diary} reaches it there.</p>
 *
 * <p>The qualified-name check is deliberately narrow, so it never reports a model the Pilot accepts. It follows a
 * qualified name only through {@code package} and {@code namespace} declarations of the same file, when the first
 * segment names exactly one of them and nothing else in the file has that name. It reports the last segment when
 * the member is either owned there as private or protected, or
 * brought in only by private or protected imports of namespaces in the file (and the namespace has no public import
 * that could also bring it in).</p>
 */
final class NamespaceAccessCheck {

    private enum Vis { PUBLIC, PRIVATE }

    private record Imp(Vis vis, String target, List<String> filters) {
    }

    private record Ns(String path, ParserRuleContext ctx, Map<String, Vis> owned, Map<String, Set<String>> kinds,
                      List<Imp> imports) {
    }

    private record Ref(String text, Token at, ParserRuleContext ctx) {
    }

    /** A plain name used in a declaration held directly by a package or namespace of this file. */
    private record SimpleRef(String name, Token at, Ns where) {
    }

    private NamespaceAccessCheck() {
    }

    /**
     * The references in a KerML parse tree to members their namespace does not make visible.
     *
     * @param tree a parse tree of a .kerml file
     * @return one error per reference, at its first token, and one per top-level public import
     */
    static List<SyntaxError> check(ParseTree tree) {
        List<SyntaxError> errors = new ArrayList<>();
        Map<ParserRuleContext, Ns> byCtx = new IdentityHashMap<>();
        Map<String, Ns> byPath = new HashMap<>();
        Map<String, Integer> nameCounts = new HashMap<>();   // every declared simple name in the file
        List<Ref> refs = new ArrayList<>();
        List<SimpleRef> simpleRefs = new ArrayList<>();

        ParseTreeWalker.DEFAULT.walk(new SysMLv2ParserBaseListener() {
            @Override
            public void enterEveryRule(ParserRuleContext ctx) {
                if (ctx instanceof SysMLv2Parser.ImportDeclarationContext imp) {
                    ParserRuleContext element = imp.getParent();
                    SysMLv2Parser.VisibilityContext v = imp.visibility();
                    if (v == null && element instanceof SysMLv2Parser.NamespaceBodyElementContext e) {
                        v = e.visibility();
                    }
                    Vis vis = v != null && v.PUBLIC() != null ? Vis.PUBLIC : Vis.PRIVATE;
                    if (element instanceof SysMLv2Parser.NamespaceBodyElementContext
                            && element.getParent() instanceof SysMLv2Parser.RootNamespaceContext
                            && v != null && v.PRIVATE() == null) {
                        Token at = v.getStart();
                        errors.add(new SyntaxError(at.getLine(), at.getCharPositionInLine(),
                            "Top level import must be private: an import at the top of a file cannot pass its "
                                + "members on (KerML 7.2.5.4, validateImportTopLevelVisibility)", at.getText()));
                    }
                    Ns owner = ownerNamespace(imp, byCtx);
                    if (owner != null) {
                        List<String> filters = new ArrayList<>();
                        for (SysMLv2Parser.FilterClauseContext f : imp.filterClause()) {
                            filters.add(f.expression().getText());
                        }
                        owner.imports().add(new Imp(vis, imp.qualifiedNameWithWildcard().getText(), filters));
                    }
                    return;
                }
                List<String> names = declaredNames(ctx);
                for (String n : names) {
                    nameCounts.merge(n, 1, Integer::sum);
                }
                if (isNamespace(ctx) && names.size() == 1) {
                    Ns parent = ownerNamespace(ctx, byCtx);
                    boolean atRoot = parent == null && atRootLevel(ctx);
                    if (parent != null || atRoot) {
                        String path = parent == null ? names.get(0) : parent.path() + "::" + names.get(0);
                        Ns ns = new Ns(path, ctx, new HashMap<>(), new HashMap<>(), new ArrayList<>());
                        byCtx.put(ctx, ns);
                        byPath.putIfAbsent(path, ns);
                    }
                }
                if (!names.isEmpty()) {
                    Ns owner = ownerNamespace(ctx, byCtx);
                    if (owner != null) {
                        for (String n : names) {
                            owner.owned().merge(n, visibilityOf(ctx), (a, b) -> a == Vis.PUBLIC ? a : b);
                            Set<String> m = metaclasses(ctx);
                            // a name declared twice, or by something this check does not classify: kind unknown
                            owner.kinds().merge(n, m == null ? Set.of("?") : m, (a, b) -> Set.of("?"));
                        }
                    }
                }
                if (ctx instanceof SysMLv2Parser.QualifiedNameContext q && q.DOUBLE_COLON().isEmpty()
                        && q.getText().startsWith("$") == false && !isDeclaredName(q) && plainReference(q)) {
                    Ns where = ownerNamespace(declarationOf(q), byCtx);
                    if (where != null) {
                        simpleRefs.add(new SimpleRef(q.getText(), q.getStart(), where));
                    }
                }
                if (ctx instanceof SysMLv2Parser.QualifiedNameContext q && q.DOUBLE_COLON().size() > 0
                        && !isDeclaredName(q)) {
                    refs.add(new Ref(q.getText(), q.getStart(), q));
                } else if (ctx instanceof SysMLv2Parser.FeatureChainContext fc && fc.DOUBLE_COLON().size() > 0) {
                    String text = fc.getText();
                    int dot = text.indexOf('.');
                    refs.add(new Ref(dot < 0 ? text : text.substring(0, dot), fc.getStart(), fc));
                }
            }
        }, tree);

        for (SimpleRef ref : simpleRefs) {
            String message = filteredOut(ref, byPath, nameCounts);
            if (message != null) {
                errors.add(new SyntaxError(ref.at().getLine(), ref.at().getCharPositionInLine(), message,
                    ref.at().getText()));
            }
        }
        for (Ref ref : refs) {
            String message = inaccessible(ref, byPath, nameCounts);
            if (message != null) {
                errors.add(new SyntaxError(ref.at().getLine(), ref.at().getCharPositionInLine(), message,
                    ref.at().getText()));
            }
        }
        return errors;
    }

    /** The message for a reference the Pilot cannot resolve, or null when it can (or this check cannot tell). */
    private static String inaccessible(Ref ref, Map<String, Ns> byPath, Map<String, Integer> nameCounts) {
        String text = ref.text().startsWith("$::") ? ref.text().substring(3) : ref.text();
        String[] segs = text.split("::");
        if (segs.length < 2) {
            return null;
        }
        Ns ns = null;
        if (ref.text().startsWith("$::")) {
            ns = byPath.get(segs[0]);
        } else {
            List<Ns> candidates = new ArrayList<>();
            for (Ns n : byPath.values()) {
                if (n.path().equals(segs[0]) || n.path().endsWith("::" + segs[0])) {
                    candidates.add(n);
                }
            }
            if (candidates.size() == 1 && nameCounts.getOrDefault(segs[0], 0) == 1) {
                ns = candidates.get(0);
            }
        }
        if (ns == null) {
            return null;
        }
        for (int i = 1; i < segs.length - 1; i++) {
            Ns inner = byPath.get(ns.path() + "::" + segs[i]);
            if (inner == null) {
                return null;   // not a namespace of this file
            }
            if (ns.owned().get(segs[i]) == Vis.PRIVATE) {
                return message(ref.text(), segs[i], ns, "is private in");
            }
            ns = inner;
        }
        String last = segs[segs.length - 1];
        Vis owned = ns.owned().get(last);
        if (owned != null) {
            return owned == Vis.PRIVATE ? message(ref.text(), last, ns, "is private in") : null;
        }
        boolean privately = false;
        boolean filtered = false;
        for (Imp imp : ns.imports()) {
            Brings brings = brings(imp, last, ns, byPath, 0);
            if (brings == Brings.UNKNOWN) {
                return null;   // an import this check cannot see into
            }
            if (brings == Brings.YES) {
                if (imp.vis() == Vis.PUBLIC) {
                    return null;   // a public import brings it in
                }
                privately = true;
            }
            filtered |= brings == Brings.FILTERED;
        }
        if (privately) {
            return message(ref.text(), last, ns, "is imported privately by");
        }
        return filtered ? message(ref.text(), last, ns, "is left out by the import filter of") : null;
    }

    /**
     * The message for a plain name that only an import filter could have brought in, or null. The name is looked
     * up from the namespace that holds the declaration outwards, as KerML 7.2.5.3 resolves it; any import this
     * check cannot see into stops the search, so it reports only when every import it meets says no and at least
     * one says "filtered out".
     */
    private static String filteredOut(SimpleRef ref, Map<String, Ns> byPath, Map<String, Integer> nameCounts) {
        String name = unquote(ref.name());
        if (nameCounts.getOrDefault(name, 0) == 0) {
            return null;   // not declared in this file: a library name, or another check's business
        }
        String filteredBy = null;
        for (Ns ns = ref.where(); ns != null; ns = parentOf(ns, byPath)) {
            if (ns.owned().containsKey(name)) {
                return null;
            }
            for (Imp imp : ns.imports()) {
                Brings b = brings(imp, name, ns, byPath, 0);
                if (b == Brings.YES || b == Brings.UNKNOWN) {
                    return null;
                }
                if (b == Brings.FILTERED && filteredBy == null) {
                    filteredBy = ns.path().substring(ns.path().lastIndexOf(':') + 1);
                }
            }
            if (parentOf(ns, byPath) == null && (byPath.containsKey(name) || !rootLevelOnly(ns, byPath))) {
                return null;   // a top-level name, or a file with other top-level members
            }
        }
        return filteredBy == null ? null
            : "Couldn't resolve reference to Element '" + name + "': an import filter leaves '" + name
                + "' out, so the imports of " + filteredBy + " do not bring it in (KerML 7.2.5.4)";
    }

    private static Ns parentOf(Ns ns, Map<String, Ns> byPath) {
        int cut = ns.path().lastIndexOf("::");
        return cut < 0 ? null : byPath.get(ns.path().substring(0, cut));
    }

    /** True when the root namespace of the file holds only top-level packages this check knows. */
    private static boolean rootLevelOnly(Ns top, Map<String, Ns> byPath) {
        ParserRuleContext root = top.ctx();
        while (root != null && !(root instanceof SysMLv2Parser.RootNamespaceContext)) {
            root = root.getParent();
        }
        if (root == null) {
            return false;
        }
        for (int i = 0; i < root.getChildCount(); i++) {
            ParseTree element = root.getChild(i);
            if (element instanceof SysMLv2Parser.NamespaceBodyElementContext e) {
                boolean known = false;
                for (Ns n : byPath.values()) {
                    known |= n.path().indexOf(':') < 0 && isWithin(n.ctx(), e);
                }
                if (!known) {
                    return false;
                }
            }
        }
        return true;
    }

    private static boolean isWithin(ParserRuleContext ctx, ParserRuleContext ancestor) {
        for (ParserRuleContext p = ctx; p != null; p = p.getParent()) {
            if (p == ancestor) {
                return true;
            }
        }
        return false;
    }

    /** True when the name is a reference to an element: not inside an import, a filter or a feature chain. */
    private static boolean plainReference(SysMLv2Parser.QualifiedNameContext q) {
        for (ParserRuleContext p = q.getParent(); p != null; p = p.getParent()) {
            if (p instanceof SysMLv2Parser.ImportDeclarationContext || p instanceof SysMLv2Parser.FilterClauseContext
                || p instanceof SysMLv2Parser.FeatureChainContext) {
                return false;
            }
            if (isBody(p)) {
                return true;
            }
        }
        return true;
    }

    /** The declaration a reference is written in (the reference itself when none is found). */
    private static ParserRuleContext declarationOf(ParserRuleContext ctx) {
        ParserRuleContext last = ctx;
        for (ParserRuleContext p = ctx.getParent(); p != null; p = p.getParent()) {
            if (isBody(p) || p instanceof SysMLv2Parser.RootNamespaceContext) {
                return last;
            }
            last = p;
        }
        return last;
    }

    private static String message(String ref, String member, Ns ns, String how) {
        String simple = ns.path().substring(ns.path().lastIndexOf(':') + 1);
        return "Couldn't resolve reference to Element '" + ref + "': '" + member + "' " + how + " " + simple
            + ", so a qualified name cannot reach it (KerML 7.2.5.2, 7.2.5.4)";
    }

    private enum Brings { YES, NO, FILTERED, UNKNOWN }

    /**
     * Whether an import brings in a member with the given name: YES or NO when the target is a namespace of this
     * file (or a member of one), FILTERED when the target has the member but a filter condition of the form
     * {@code [@Metaclass]} leaves it out, UNKNOWN when this check cannot tell.
     */
    private static Brings brings(Imp imp, String name, Ns importer, Map<String, Ns> byPath, int depth) {
        if (depth > 8) {
            return Brings.UNKNOWN;
        }
        String target = imp.target();
        if (target.equals("KerML::*") || target.equals("KerML::**")) {
            return KERML_NAMES.contains(name) ? Brings.YES : Brings.NO;   // the reflective metaclasses only
        }
        boolean recursive = target.endsWith("::**");
        boolean all = !recursive && target.endsWith("::*");
        String base = recursive ? target.substring(0, target.length() - 4) : all ? target.substring(0, target.length() - 3) : target;
        if (recursive && base.endsWith("::*")) {
            return Brings.UNKNOWN;
        }
        Ns from;
        String member;
        if (all || recursive) {
            from = resolveNamespace(base, importer, byPath);
            if (from == null) {
                return Brings.UNKNOWN;   // not a namespace of this file
            }
            if (recursive) {
                for (String path : byPath.keySet()) {
                    if (path.startsWith(from.path() + "::")) {
                        return Brings.UNKNOWN;   // nested namespaces and their names: not followed
                    }
                }
            }
            if (!from.owned().containsKey(name)) {
                // not owned there: maybe passed on by one of its public imports
                Brings passed = Brings.NO;
                for (Imp inner : from.imports()) {
                    if (inner.vis() != Vis.PUBLIC) {
                        continue;   // a private import is not passed on
                    }
                    Brings b = brings(inner, name, from, byPath, depth + 1);
                    if (b == Brings.UNKNOWN || b == Brings.YES) {
                        return imp.filters().isEmpty() ? b : Brings.UNKNOWN;
                    }
                    if (b == Brings.FILTERED) {
                        passed = Brings.FILTERED;
                    }
                }
                return passed;
            }
            if (from.owned().get(name) != Vis.PUBLIC) {
                return Brings.NO;
            }
            member = name;
        } else {
            int cut = base.lastIndexOf("::");
            if (cut < 0) {
                return Brings.UNKNOWN;
            }
            member = base.substring(cut + 2);
            from = resolveNamespace(base.substring(0, cut), importer, byPath);
            if (from == null) {
                return Brings.UNKNOWN;
            }
            if (!member.equals(name)) {
                return Brings.NO;
            }
        }
        if (imp.filters().isEmpty()) {
            return Brings.YES;
        }
        Set<String> kinds = from.kinds().get(member);
        if (kinds == null || kinds.contains("?")) {
            return Brings.UNKNOWN;
        }
        boolean kermlImported = importer.imports().stream()
            .anyMatch(i -> i.target().equals("KerML::*") || i.target().equals("KerML::**"));
        for (String f : imp.filters()) {
            java.util.regex.Matcher m = java.util.regex.Pattern.compile("@(KerML::)?([A-Za-z]+)").matcher(f);
            if (!m.matches() || (m.group(1) == null && !kermlImported) || !KNOWN_METACLASSES.contains(m.group(2))) {
                return Brings.UNKNOWN;   // a filter this check does not evaluate
            }
            if (!kinds.contains(m.group(2))) {
                return Brings.FILTERED;
            }
        }
        return Brings.YES;
    }

    /** The names an import of the KerML library package makes visible (kerml-reflective-names.txt). */
    private static final Set<String> KERML_NAMES = loadNames("kerml-reflective-names.txt");

    private static Set<String> loadNames(String resource) {
        Set<String> names = new java.util.HashSet<>();
        try (java.io.InputStream in = NamespaceAccessCheck.class.getResourceAsStream(resource)) {
            if (in == null) {
                return names;
            }
            java.io.BufferedReader reader = new java.io.BufferedReader(
                new java.io.InputStreamReader(in, java.nio.charset.StandardCharsets.UTF_8));
            for (String line = reader.readLine(); line != null; line = reader.readLine()) {
                if (!line.startsWith("#") && !line.isBlank()) {
                    names.add(line.trim());
                }
            }
        } catch (java.io.IOException e) {
            throw new java.io.UncheckedIOException(e);
        }
        return names;
    }

    private static final Set<String> KNOWN_METACLASSES = Set.of("Element", "Namespace", "Package", "Type", "Classifier",
        "DataType", "Class", "Structure", "Association", "AssociationStructure", "Behavior", "Function", "Predicate",
        "Interaction", "Metaclass", "Feature", "Step", "Connector", "BindingConnector", "Relationship");

    /** The KerML metaclasses a declaration is an instance of, or null when this check does not classify it. */
    private static Set<String> metaclasses(ParserRuleContext ctx) {
        List<String> m = new ArrayList<>(List.of("Element"));
        if (ctx instanceof SysMLv2Parser.PackageDeclarationContext || ctx instanceof SysMLv2Parser.LibraryPackageDeclarationContext) {
            m.addAll(List.of("Namespace", "Package"));
            return Set.copyOf(m);
        }
        m.addAll(List.of("Namespace", "Type"));
        if (ctx instanceof SysMLv2Parser.TypeDefinitionContext) {
            return Set.copyOf(m);
        }
        if (ctx instanceof SysMLv2Parser.FeatureDefinitionContext || ctx instanceof SysMLv2Parser.SimpleFeatureContext
            || ctx instanceof SysMLv2Parser.PrefixedFeatureDeclarationContext
            || ctx instanceof SysMLv2Parser.ImplicitFeatureDeclarationContext) {
            m.add("Feature");
            return Set.copyOf(m);
        }
        if (ctx instanceof SysMLv2Parser.StepUsageContext) {
            m.addAll(List.of("Feature", "Step"));
            return Set.copyOf(m);
        }
        m.add("Classifier");
        if (ctx instanceof SysMLv2Parser.ClassifierDefinitionContext) {
            return Set.copyOf(m);
        }
        if (ctx instanceof SysMLv2Parser.DatatypeDefinitionContext) {
            m.add("DataType");
            return Set.copyOf(m);
        }
        if (ctx instanceof SysMLv2Parser.AssocDefinitionContext a) {
            m.addAll(List.of("Association", "Relationship"));
            if (a.ASSOC_STRUCT() != null) {
                m.addAll(List.of("AssociationStructure", "Structure", "Class"));
            }
            return Set.copyOf(m);
        }
        m.add("Class");
        if (ctx instanceof SysMLv2Parser.ClassDefinitionContext) {
            return Set.copyOf(m);
        }
        if (ctx instanceof SysMLv2Parser.StructDefinitionContext) {
            m.add("Structure");
            return Set.copyOf(m);
        }
        if (ctx instanceof SysMLv2Parser.MetaclassDefinitionContext) {
            m.addAll(List.of("Structure", "Metaclass"));
            return Set.copyOf(m);
        }
        m.add("Behavior");
        if (ctx instanceof SysMLv2Parser.BehaviorDefinitionContext) {
            return Set.copyOf(m);
        }
        if (ctx instanceof SysMLv2Parser.FunctionDefinitionContext) {
            m.add("Function");
            return Set.copyOf(m);
        }
        if (ctx instanceof SysMLv2Parser.PredicateDefinitionContext) {
            m.addAll(List.of("Function", "Predicate"));
            return Set.copyOf(m);
        }
        if (ctx instanceof SysMLv2Parser.InteractionDefinitionContext) {
            m.addAll(List.of("Interaction", "Association", "Relationship"));
            return Set.copyOf(m);
        }
        return null;
    }

    /** A namespace of this file named by a qualified name used inside {@code importer}, or null. */
    private static Ns resolveNamespace(String qn, Ns importer, Map<String, Ns> byPath) {
        String q = qn.startsWith("$::") ? qn.substring(3) : qn;
        String scope = importer.path();
        while (true) {
            Ns ns = byPath.get(scope.isEmpty() ? q : scope + "::" + q);
            if (ns != null) {
                return ns;
            }
            if (scope.isEmpty()) {
                return null;
            }
            int cut = scope.lastIndexOf("::");
            scope = cut < 0 ? "" : scope.substring(0, cut);
        }
    }

    private static boolean isNamespace(ParserRuleContext ctx) {
        return ctx instanceof SysMLv2Parser.PackageDeclarationContext
            || ctx instanceof SysMLv2Parser.LibraryPackageDeclarationContext
            || ctx instanceof SysMLv2Parser.NamespaceDeclarationContext;
    }

    /** True when the declaration is a member written directly at the top of the file. */
    private static boolean atRootLevel(ParserRuleContext ctx) {
        for (ParserRuleContext p = ctx.getParent(); p != null; p = p.getParent()) {
            if (p instanceof SysMLv2Parser.RootNamespaceContext) {
                return true;
            }
            if (isBody(p)) {
                return false;
            }
        }
        return false;
    }

    /** The namespace (package or namespace of this file) whose body directly holds the declaration, or null. */
    private static Ns ownerNamespace(ParserRuleContext ctx, Map<ParserRuleContext, Ns> byCtx) {
        for (ParserRuleContext p = ctx.getParent(); p != null; p = p.getParent()) {
            if (p instanceof SysMLv2Parser.PackageBodyContext || p instanceof SysMLv2Parser.NamespaceBodyContext) {
                return byCtx.get(p.getParent());
            }
            if (isBody(p) || p instanceof SysMLv2Parser.RootNamespaceContext) {
                return null;
            }
        }
        return null;
    }

    private static boolean isBody(ParserRuleContext p) {
        return p instanceof SysMLv2Parser.PackageBodyContext || p instanceof SysMLv2Parser.NamespaceBodyContext
            || p instanceof SysMLv2Parser.DefinitionBodyContext || p instanceof SysMLv2Parser.UsageBodyContext;
    }

    private static Vis visibilityOf(ParserRuleContext ctx) {
        for (ParserRuleContext p = ctx; p != null; p = p.getParent()) {
            if (p instanceof SysMLv2Parser.NamespaceBodyElementContext e) {
                SysMLv2Parser.VisibilityContext v = e.visibility();
                return v != null && v.PUBLIC() == null ? Vis.PRIVATE : Vis.PUBLIC;
            }
            if (p != ctx && isBody(p)) {
                return Vis.PUBLIC;
            }
        }
        return Vis.PUBLIC;
    }

    /** True when the qualified name is the name in a package or namespace declaration, not a reference. */
    private static boolean isDeclaredName(SysMLv2Parser.QualifiedNameContext q) {
        return isNamespace(q.getParent());
    }

    private static List<String> declaredNames(ParserRuleContext ctx) {
        List<String> out = new ArrayList<>();
        for (int i = 0; i < ctx.getChildCount(); i++) {
            ParseTree child = ctx.getChild(i);
            if (child instanceof SysMLv2Parser.DeclarationNameContext || child instanceof SysMLv2Parser.UsageNameContext
                || child instanceof SysMLv2Parser.AliasNameContext) {
                ParserRuleContext c = (ParserRuleContext) child;
                for (int j = 0; j < c.getChildCount(); j++) {
                    if (c.getChild(j) instanceof TerminalNode) {
                        continue;
                    }
                    String text = c.getChild(j).getText();
                    if (c.getChild(j) instanceof SysMLv2Parser.ShortNameContext) {
                        text = text.replaceAll("^<|>$", "");
                    }
                    out.add(unquote(text));
                }
            } else if (child instanceof SysMLv2Parser.QualifiedNameContext q && isNamespace(ctx)) {
                out.add(unquote(q.getText().split("::")[0]));
            }
        }
        return out;
    }

    private static String unquote(String name) {
        return name.length() > 1 && name.startsWith("'") && name.endsWith("'")
            ? name.substring(1, name.length() - 1) : name;
    }
}
