package com.validator.parser;

import com.validator.parser.SysMLv2ParserFacade.SyntaxError;
import org.antlr.v4.runtime.ParserRuleContext;
import org.antlr.v4.runtime.Token;
import org.antlr.v4.runtime.TokenStream;
import org.antlr.v4.runtime.tree.ParseTree;
import org.antlr.v4.runtime.tree.ParseTreeWalker;
import org.antlr.v4.runtime.tree.TerminalNode;

import java.io.BufferedReader;
import java.io.IOException;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Deque;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * Reports KerML feature declarations the OMG Pilot Implementation 0.63.0 rejects and the grammar accepts.
 *
 * <ul>
 *   <li>Two feature properties that exclude each other (KerML 7.3.4.2, p. 34): {@code composite} with
 *       {@code portion}, and {@code var} with {@code const}. The Pilot reports a syntax error on the second
 *       keyword.</li>
 *   <li>A feature chain of one feature ({@code feature f chains fan;}). KerML 7.3.4.6: "If a feature has any
 *       chaining features, then it must have at least two." Pilot: validateFeatureChainingFeatureNotOne.</li>
 *   <li>A feature chain with a name that resolves to nothing ({@code chains fan.vanes}). Pilot: "Couldn't
 *       resolve reference to Feature". To never report a model the Pilot accepts, a name is reported only when
 *       it is declared nowhere in the file and is not an identifier of the KerML Kernel Libraries, and only in
 *       files that import nothing but library packages.</li>
 *   <li>A {@code nonunique} feature that subsets or redefines a unique feature (KerML 7.3.4.4, p. 36: "If a
 *       subsetted feature is unique, then the subsetting feature must not be specified as non-unique"). Pilot:
 *       validateSubsettingUniquenessConformance. Only targets declared in the same file are checked.</li>
 * </ul>
 */
final class FeatureDeclarationCheck {

    /** Kernel and Systems library packages: importing these brings no user feature names into scope. */
    private static final Set<String> LIBRARY_PACKAGES = Set.of(
        "Base", "ScalarValues", "Occurrences", "Objects", "Links", "Performances", "Transfers", "Clocks",
        "Observation", "Triggers", "SpatialFrames", "Metaobjects", "KerML", "Collections", "BaseFunctions",
        "DataFunctions", "ScalarFunctions", "BooleanFunctions", "IntegerFunctions", "NaturalFunctions",
        "RationalFunctions", "RealFunctions", "ComplexFunctions", "StringFunctions", "TrigFunctions",
        "SequenceFunctions", "CollectionFunctions", "ControlFunctions", "OccurrenceFunctions", "VectorFunctions",
        "VectorValues", "ControlPerformances", "StatePerformances", "TransitionPerformances",
        "FeatureReferencingPerformances");

    /** Feature property keywords that may stand before 'feature' (KerML 7.3.4.2). */
    private static final Set<String> PREFIX_WORDS = Set.of(
        "in", "out", "inout", "derived", "abstract", "composite", "portion", "var", "const", "end", "member");

    private static final Set<String> LIBRARY_NAMES = loadLibraryNames();

    private enum Kind { NAMESPACE, TYPE, FEATURE, OTHER }

    private record Scope(Kind kind, String name) {
    }

    /** A type declared in the file: where it is, what it specializes, and its own features by name. */
    private record TypeDecl(List<String> enclosing, List<String> supers, Map<String, Boolean> features) {
    }

    /** A nonunique feature's subsetting or redefinition, to check once all types are known. */
    private record Use(String owner, List<String> scope, String target, boolean redefines, Token at) {
    }

    private FeatureDeclarationCheck() {
    }

    /**
     * The feature declarations in a KerML parse tree that the Pilot rejects.
     *
     * @param tree a parse tree of a .kerml file
     * @param tokens the tokens it was parsed from
     * @return one error per problem
     */
    static List<SyntaxError> check(ParseTree tree, TokenStream tokens) {
        List<SyntaxError> errors = new ArrayList<>(exclusiveProperties(tokens));

        Map<String, TypeDecl> types = new HashMap<>();
        Set<String> declaredNames = new HashSet<>();
        List<ParserRuleContext> chains = new ArrayList<>();
        List<Use> uses = new ArrayList<>();
        boolean[] userImports = {false};
        Deque<Scope> stack = new ArrayDeque<>();
        Map<ParserRuleContext, Boolean> pushed = new HashMap<>();

        ParseTreeWalker.DEFAULT.walk(new SysMLv2ParserBaseListener() {
            @Override
            public void enterEveryRule(ParserRuleContext ctx) {
                if (ctx instanceof SysMLv2Parser.ImportDeclarationContext imp) {
                    String target = imp.qualifiedNameWithWildcard().getText();
                    int i = target.indexOf("::");
                    if (!LIBRARY_PACKAGES.contains(i < 0 ? target : target.substring(0, i))) {
                        userImports[0] = true;
                    }
                }
                if (ctx instanceof SysMLv2Parser.DeclarationNameContext d && d.name() != null) {
                    declaredNames.add(unquote(d.name().getText()));
                }
                if (ctx instanceof SysMLv2Parser.UsageNameContext u && u.name() != null) {
                    declaredNames.add(unquote(u.name().getText()));
                }
                if (ctx instanceof SysMLv2Parser.FeatureRelationshipContext rel && rel.CHAINS() != null) {
                    chains.add(rel);
                }
                Kind kind = kindOf(ctx);
                if (kind == null) {
                    return;
                }
                List<String> enclosing = path(stack);
                String name = nameOf(ctx);
                Scope owner = stack.peek();
                if (kind == Kind.TYPE && name != null && enclosing != null) {
                    List<String> supers = new ArrayList<>();
                    SysMLv2Parser.TypeRelationshipsContext rels =
                        ctx.getRuleContext(SysMLv2Parser.TypeRelationshipsContext.class, 0);
                    if (rels != null) {
                        for (SysMLv2Parser.TypeRelationshipContext rel : rels.typeRelationship()) {
                            if (rel.specializesClause() != null) {
                                supers.addAll(targets(rel.specializesClause()));
                            }
                        }
                    }
                    types.put(join(enclosing, name), new TypeDecl(enclosing, supers, new HashMap<>()));
                }
                if (kind == Kind.FEATURE && owner != null && owner.kind() == Kind.TYPE && enclosing != null) {
                    String ownerPath = String.join("::", enclosing);
                    boolean nonunique = hasOwnToken(ctx, SysMLv2Lexer.NONUNIQUE);
                    TypeDecl decl = types.get(ownerPath);
                    if (decl != null && name != null) {
                        decl.features().put(name, nonunique);
                    }
                    SysMLv2Parser.FeatureRelationshipsContext rels =
                        ctx.getRuleContext(SysMLv2Parser.FeatureRelationshipsContext.class, 0);
                    if (nonunique && rels != null) {
                        for (SysMLv2Parser.FeatureRelationshipContext rel : rels.featureRelationship()) {
                            SysMLv2Parser.TypeRelationshipContext tr = rel.typeRelationship();
                            if (tr == null) {
                                continue;
                            }
                            boolean redefines = tr.redefinesClause() != null;
                            ParserRuleContext clause = redefines ? tr.redefinesClause()
                                : tr.subsetsClause() != null ? tr.subsetsClause() : tr.specializesClause();
                            if (clause == null) {
                                continue;
                            }
                            for (ParserRuleContext target : targetContexts(clause)) {
                                uses.add(new Use(ownerPath, enclosing, target.getText(), redefines, target.getStart()));
                            }
                        }
                    }
                }
                stack.push(new Scope(kind, name));
                pushed.put(ctx, Boolean.TRUE);
            }

            @Override
            public void exitEveryRule(ParserRuleContext ctx) {
                if (pushed.remove(ctx) != null) {
                    stack.pop();
                }
            }
        }, tree);

        for (ParserRuleContext rel : chains) {
            ParserRuleContext chain = rel.getRuleContext(SysMLv2Parser.FeatureChainContext.class, 0);
            if (chain == null) {
                chain = rel.getRuleContext(SysMLv2Parser.QualifiedNameContext.class, 0);
            }
            if (chain == null) {
                continue;
            }
            if (!chain.getText().contains(".")) {
                Token at = chain.getStart();
                errors.add(new SyntaxError(at.getLine(), at.getCharPositionInLine(),
                    "'" + chain.getText() + "': Cannot have only one chaining feature. A feature chain needs at "
                        + "least two features, as in 'chains a.b' (KerML 7.3.4.6, validateFeatureChainingFeatureNotOne)",
                    chain.getText()));
            } else if (!userImports[0]) {
                for (int i = 0; i < chain.getChildCount(); i++) {
                    if (!(chain.getChild(i) instanceof SysMLv2Parser.NameContext part)) {
                        continue;
                    }
                    String n = unquote(part.getText());
                    if (!declaredNames.contains(n) && !LIBRARY_NAMES.contains(n)) {
                        Token at = part.getStart();
                        errors.add(new SyntaxError(at.getLine(), at.getCharPositionInLine(),
                            "Couldn't resolve reference to Feature '" + n + "' in the feature chain '"
                                + chain.getText() + "': no feature of that name is declared (KerML 7.3.4.6)", n));
                        break;
                    }
                }
            }
        }

        for (Use use : uses) {
            if (use.target().contains(".")) {
                continue;
            }
            Boolean targetNonunique = findFeature(use, types);
            if (Boolean.FALSE.equals(targetNonunique)) {
                Token at = use.at();
                errors.add(new SyntaxError(at.getLine(), at.getCharPositionInLine(),
                    "'" + use.target() + "': Subsetting/redefining feature cannot be nonunique if subsetted/redefined "
                        + "feature is unique. Mark '" + use.target() + "' nonunique too, or drop nonunique here "
                        + "(KerML 7.3.4.4, validateSubsettingUniquenessConformance)", use.target()));
            }
        }
        return errors;
    }

    /** composite with portion, or var with const, in one run of feature property keywords. */
    private static List<SyntaxError> exclusiveProperties(TokenStream tokens) {
        List<SyntaxError> errors = new ArrayList<>();
        Set<String> run = new HashSet<>();
        for (int i = 0; i < tokens.size(); i++) {
            Token t = tokens.get(i);
            if (t.getChannel() != Token.DEFAULT_CHANNEL) {
                continue;
            }
            String w = t.getText();
            if (!PREFIX_WORDS.contains(w)) {
                run.clear();
                continue;
            }
            String clash = switch (w) {
                case "portion" -> run.contains("composite") ? "composite" : null;
                case "composite" -> run.contains("portion") ? "portion" : null;
                case "const" -> run.contains("var") ? "var" : null;
                case "var" -> run.contains("const") ? "const" : null;
                default -> null;
            };
            if (clash != null) {
                errors.add(new SyntaxError(t.getLine(), t.getCharPositionInLine(),
                    "no viable alternative at input '" + w + "': a feature cannot be both " + clash + " and " + w
                        + " (KerML 7.3.4.2)", w));
            }
            run.add(w);
        }
        return errors;
    }

    /**
     * Whether the target feature is nonunique: TRUE or FALSE when it is found among the features of the owning type
     * (subsets only), its general types declared in the file, or the type a qualified name names; null otherwise.
     */
    private static Boolean findFeature(Use use, Map<String, TypeDecl> types) {
        String target = use.target();
        if (target.contains("::")) {
            int i = target.lastIndexOf("::");
            String typePath = resolve(target.substring(0, i), use.scope(), types);
            return typePath == null ? null : inherited(typePath, target.substring(i + 2), types, true);
        }
        return inherited(use.owner(), target, types, !use.redefines());
    }

    private static Boolean inherited(String typePath, String name, Map<String, TypeDecl> types, boolean includeSelf) {
        Deque<String> todo = new ArrayDeque<>();
        Set<String> seen = new HashSet<>();
        todo.push(typePath);
        boolean first = true;
        while (!todo.isEmpty()) {
            String t = todo.pop();
            if (!seen.add(t)) {
                continue;
            }
            TypeDecl decl = types.get(t);
            if (decl == null) {
                continue;
            }
            if ((includeSelf || !first) && decl.features().containsKey(name)) {
                return decl.features().get(name);
            }
            first = false;
            for (String sup : decl.supers()) {
                String resolved = sup.contains(".") ? null : resolve(sup, decl.enclosing(), types);
                if (resolved != null) {
                    todo.push(resolved);
                }
            }
        }
        return null;
    }

    /** True when the feature declaration itself (not its body) has the given token. */
    private static boolean hasOwnToken(ParseTree node, int type) {
        for (int i = 0; i < node.getChildCount(); i++) {
            ParseTree child = node.getChild(i);
            if (child instanceof TerminalNode term && term.getSymbol().getType() == type) {
                return true;
            }
            if (child instanceof SysMLv2Parser.UsageBodyContext || child instanceof SysMLv2Parser.DefinitionBodyContext) {
                continue;
            }
            if (child instanceof ParserRuleContext && hasOwnToken(child, type)) {
                return true;
            }
        }
        return false;
    }

    private static Set<String> loadLibraryNames() {
        Set<String> names = new HashSet<>();
        try (InputStream in = FeatureDeclarationCheck.class.getResourceAsStream("kerml-library-names.txt")) {
            if (in == null) {
                return names;
            }
            BufferedReader reader = new BufferedReader(new InputStreamReader(in, StandardCharsets.UTF_8));
            for (String line = reader.readLine(); line != null; line = reader.readLine()) {
                if (!line.isBlank() && !line.startsWith("#")) {
                    names.add(line.trim());
                }
            }
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
        return names;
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
            || !hasBody(ctx)) {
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
