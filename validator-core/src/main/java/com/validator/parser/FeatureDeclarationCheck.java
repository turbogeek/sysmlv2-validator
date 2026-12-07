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
 *   <li>A {@code var} feature that subsets or redefines a {@code const} feature. Pilot:
 *       validateSubsettingConstantConformance. Only targets declared in the same file are checked.</li>
 *   <li>A {@code portion} that is also {@code var} or {@code const} (KerML 7.3.4.2: "Portions cannot be variable or
 *       constant"). Pilot: validateFeaturePortionNotVariable.</li>
 *   <li>A {@code var} feature outside an occurrence type (KerML 7.4.3, p. 41): owned by a package, a
 *       {@code datatype}, a plain {@code assoc}, or a {@code type} or {@code classifier} that specializes
 *       nothing. Pilot: validateFeatureIsVariable, "Must be owned by an occurrence type".</li>
 *   <li>A behavior or function that specializes one general behavior in the file and declares a parameter whose
 *       direction differs from the parameter at the same position (KerML 7.4.7.2, p. 52: "The redefining parameters
 *       shall have the same direction"). Pilot: validateRedefinitionDirectionConformance.</li>
 *   <li>A succession or connector end naming a feature declared nowhere ({@code succession mix then bake;} with no
 *       {@code bake}), a flow end naming an undeclared feature, or naming a type instead of a feature ({@code connector :InsideOf from Dock to home;} where
 *       {@code Dock} is a struct), under the same conditions as the feature chain check. Pilot: "Couldn't resolve
 *       reference to Feature".</li>
 *   <li>A flow end written as a plain name ({@code flow hold to bay;}) instead of a dotted chain or qualified name
 *       (KerML 7.4.10.3). Pilot: validateFlowEndSubsetting, "Cannot identify flow end (use dot notation)".</li>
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

    /** The members of each Kernel Library package, by package name: what an import of that package makes visible. */
    private static final Map<String, Set<String>> LIBRARY_MEMBERS = loadLibraryMembers();

    private enum Kind { NAMESPACE, TYPE, FEATURE, OTHER }

    /**
     * An enclosing declaration.
     *
     * @param kind what it declares
     * @param name its name, or null
     * @param occurrence TRUE for an occurrence type, FALSE for a type that cannot be one, null when unknown
     */
    private record Scope(Kind kind, String name, Boolean occurrence) {
    }

    /**
     * What the checks need to know about a feature declared in a type.
     *
     * @param nonunique whether it is declared nonunique
     * @param constant whether it is declared const
     */
    private record Flags(boolean nonunique, boolean constant) {
    }

    /** A type declared in the file: where it is, what it specializes, and its own features by name. */
    private record TypeDecl(List<String> enclosing, List<String> supers, Map<String, Flags> features, boolean behavior,
                            List<Param> params) {
    }

    /**
     * A directed feature of a behavior or function, in the order declared.
     *
     * @param name its name, or null
     * @param direction in, out or inout
     * @param explicit whether it names what it redefines
     * @param at where it is declared
     */
    private record Param(String name, String direction, boolean explicit, Token at) {
    }

    /** A nonunique or variable feature's subsetting or redefinition, to check once all types are known. */
    private record Use(String owner, List<String> scope, String target, boolean redefines, Token at,
                       boolean nonunique, boolean variable) {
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
    @SuppressWarnings("unchecked")
    static List<SyntaxError> check(ParseTree tree, TokenStream tokens) {
        List<SyntaxError> errors = new ArrayList<>(exclusiveProperties(tokens));

        Map<String, TypeDecl> types = new HashMap<>();
        Set<String> declaredNames = new HashSet<>();
        Set<String> typeNames = new HashSet<>();
        Set<String> featureNames = new HashSet<>();
        List<ParserRuleContext> chains = new ArrayList<>();
        List<ParserRuleContext> connectorEnds = new ArrayList<>();
        List<ParserRuleContext> flowEnds = new ArrayList<>();
        List<Use> uses = new ArrayList<>();
        boolean[] userImports = {false};
        Set<String> imported = new HashSet<>();
        List<SysMLv2Parser.QualifiedNameContext> invocations = new ArrayList<>();
        Map<ParserRuleContext, Integer> returns = new HashMap<>();
        List<SysMLv2Parser.NameContext> arrows = new ArrayList<>();
        Map<String, Integer> assocEnds = new HashMap<>();
        List<Object[]> assocChecks = new ArrayList<>();
        List<Object[]> qualifiedEnds = new ArrayList<>();
        List<Object[]> naryConnectors = new ArrayList<>();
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
                    } else if (i < 0) {
                        // An import of a whole package: its members are still named with the package name.
                        imported.add(target);
                    } else if (target.endsWith("::*") && target.indexOf("::") == target.length() - 3) {
                        imported.addAll(LIBRARY_MEMBERS.getOrDefault(target.substring(0, i), Set.of()));
                    } else if (target.endsWith("::**") || target.lastIndexOf("::") != i) {
                        userImports[0] = true;
                    } else {
                        imported.add(target.substring(i + 2).replace("'", ""));
                    }
                }
                if (ctx instanceof SysMLv2Parser.ReturnFeatureContext ret) {
                    ParserRuleContext body = enclosingBody(ret);
                    int count = returns.merge(body, 1, Integer::sum);
                    if (count == 2) {
                        Token at = ret.getStart();
                        errors.add(new SyntaxError(at.getLine(), at.getCharPositionInLine(),
                            "Only one return parameter is allowed: a function has exactly one result parameter "
                                + "(KerML 7.4.8.1, validateFunctionResultParameterMembership)", "return"));
                    }
                }
                if (ctx instanceof SysMLv2Parser.ExpressionStatementContext st && st.SEMICOLON() != null) {
                    Token at = st.SEMICOLON().getSymbol();
                    errors.add(new SyntaxError(at.getLine(), at.getCharPositionInLine(),
                        "extraneous input ';': a result expression is written without a final semicolon "
                            + "(KerML 7.4.8.2, p. 55)", ";"));
                }
                if (ctx instanceof SysMLv2Parser.InvocationExpressionContext inv) {
                    invocations.add(inv.qualifiedName());
                }
                if (ctx instanceof SysMLv2Parser.SequenceSuffixContext suf && suf.ARROW() != null && suf.name() != null) {
                    arrows.add(suf.name());
                }
                if (ctx instanceof SysMLv2Parser.PrimaryExpressionContext prim && prim.baseExpression().nameExpression() != null
                        && !prim.sequenceSuffix().isEmpty() && prim.sequenceSuffix(0).LPAREN() != null
                        && prim.sequenceSuffix(0).ARROW() == null && prim.sequenceSuffix(0).DOT() == null) {
                    // 'size(n)' parses as a name followed by an invocation suffix
                    invocations.add(prim.baseExpression().nameExpression().qualifiedName());
                }
                if (ctx instanceof SysMLv2Parser.DeclarationNameContext d && d.name() != null) {
                    declaredNames.add(unquote(d.name().getText()));
                }
                if (ctx instanceof SysMLv2Parser.UsageNameContext u && u.name() != null) {
                    declaredNames.add(unquote(u.name().getText()));
                    featureNames.add(unquote(u.name().getText()));
                }
                if (ctx instanceof SysMLv2Parser.QualifiedNameContext q && q.getStop() != null
                        && q.getStop().getStopIndex() - q.getStart().getStartIndex() + 1 > q.getText().length()) {
                    // the Pilot links 'A::  B' as one name with the space in it, and finds nothing
                    Token at = q.getStart();
                    errors.add(new SyntaxError(at.getLine(), at.getCharPositionInLine(),
                        "Couldn't resolve reference to '" + q.getText() + "': a qualified name is written without spaces or "
                            + "line breaks around '::' (the Pilot reads the gap as part of the name)", q.getText()));
                }
                if (ctx instanceof SysMLv2Parser.FlowConnectionUsageContext flow) {
                    flowEnds.addAll(flow.expression());
                    if (flow.flowEndpoints() != null) {
                        flowEnds.addAll(flow.flowEndpoints().expression());
                    }
                }
                if (ctx instanceof SysMLv2Parser.SuccessionUsageContext succ && succ.FLOW() != null) {
                    flowEnds.addAll(succ.expression());
                }
                if (ctx instanceof SysMLv2Parser.ConnectionEndContext end && end.expression() != null) {
                    connectorEnds.add(end.expression());
                    qualifiedEnds.add(new Object[] {end.expression(), namedPath(stack)});
                }
                if ((ctx instanceof SysMLv2Parser.AssocDefinitionContext || ctx instanceof SysMLv2Parser.InteractionDefinitionContext)
                        && ctx.getRuleContext(SysMLv2Parser.DeclarationNameContext.class, 0) != null) {
                    // associations and interactions (which are associations too, KerML 7.4.10.2) link two or more things
                    SysMLv2Parser.DeclarationNameContext dn = ctx.getRuleContext(SysMLv2Parser.DeclarationNameContext.class, 0);
                    List<String> at = namedPath(stack);
                    String name = unquote(dn.getText());
                    assocEnds.put(join(at, name), endCount(ctx.getRuleContext(SysMLv2Parser.DefinitionBodyContext.class, 0), tokens));
                    SysMLv2Parser.TypeRelationshipsContext tr = ctx.getRuleContext(SysMLv2Parser.TypeRelationshipsContext.class, 0);
                    boolean hasSupers = tr != null && !tr.getText().isEmpty();
                    if (!hasSupers && !prefixWords(ctx, tokens).contains("abstract")) {
                        assocChecks.add(new Object[] {dn, join(at, name)});
                    }
                }
                if (ctx instanceof SysMLv2Parser.ConnectorDefinitionContext con && con.LPAREN() != null
                        && con.connectionEnd().size() > 2 && con.featureRelationships() != null) {
                    naryConnectors.add(new Object[] {con, namedPath(stack)});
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
                if (name != null) {
                    (kind == Kind.TYPE ? typeNames : featureNames).add(name);
                }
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
                    boolean behavior = ctx instanceof SysMLv2Parser.BehaviorDefinitionContext
                        || ctx instanceof SysMLv2Parser.FunctionDefinitionContext
                        || ctx instanceof SysMLv2Parser.PredicateDefinitionContext
                        || ctx instanceof SysMLv2Parser.InteractionDefinitionContext;
                    types.put(join(enclosing, name), new TypeDecl(enclosing, supers, new HashMap<>(), behavior, new ArrayList<>()));
                }
                if (kind == Kind.FEATURE && owner != null && owner.kind() == Kind.TYPE && enclosing != null) {
                    String ownerPath = String.join("::", enclosing);
                    boolean nonunique = hasOwnToken(ctx, SysMLv2Lexer.NONUNIQUE);
                    Set<String> prefix = prefixWords(ctx, tokens);
                    boolean variable = prefix.contains("var");
                    TypeDecl decl = types.get(ownerPath);
                    if (decl != null && name != null) {
                        decl.features().put(name, new Flags(nonunique, prefix.contains("const")));
                    }
                    String direction = prefix.contains("inout") ? "inout" : prefix.contains("in") ? "in"
                        : prefix.contains("out") ? "out" : null;
                    if (decl != null && decl.behavior() && direction != null) {
                        boolean explicit = false;
                        SysMLv2Parser.FeatureRelationshipsContext prels =
                            ctx.getRuleContext(SysMLv2Parser.FeatureRelationshipsContext.class, 0);
                        if (prels != null) {
                            for (SysMLv2Parser.FeatureRelationshipContext rel : prels.featureRelationship()) {
                                SysMLv2Parser.TypeRelationshipContext tr = rel.typeRelationship();
                                if (tr != null && tr.redefinesClause() != null) {
                                    explicit = true;
                                }
                            }
                        }
                        decl.params().add(new Param(name, direction, explicit, ctx.getStart()));
                    }
                    SysMLv2Parser.FeatureRelationshipsContext rels =
                        ctx.getRuleContext(SysMLv2Parser.FeatureRelationshipsContext.class, 0);
                    if ((nonunique || variable) && rels != null) {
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
                                uses.add(new Use(ownerPath, enclosing, target.getText(), redefines, target.getStart(),
                                    nonunique, variable));
                            }
                        }
                    }
                }
                if (kind == Kind.FEATURE && prefixWords(ctx, tokens).contains("var")
                    && (owner == null || owner.kind() == Kind.NAMESPACE
                        || owner.kind() == Kind.TYPE && Boolean.FALSE.equals(owner.occurrence()))) {
                    Token at = ctx.getStart();
                    errors.add(new SyntaxError(at.getLine(), at.getCharPositionInLine(),
                        "'" + (name == null ? "var feature" : name) + "': Must be owned by an occurrence type. A var "
                            + "feature belongs in a class, struct, behavior or other occurrence type, not in a "
                            + "package, datatype or plain assoc (KerML 7.4.3, validateFeatureIsVariable)",
                        name == null ? "var" : name));
                }
                stack.push(new Scope(kind, name, kind == Kind.TYPE ? occurrence(ctx) : null));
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
            Flags target = findFeature(use, types);
            if (target == null) {
                continue;
            }
            if (use.variable() && target.constant()) {
                Token at = use.at();
                errors.add(new SyntaxError(at.getLine(), at.getCharPositionInLine(),
                    "'" + use.target() + "': Subsetting/redefining feature must be constant if subsetted/redefined "
                        + "feature is constant. A var feature cannot subset or redefine the const feature '"
                        + use.target() + "' (KerML 7.3.4.2, validateSubsettingConstantConformance)", use.target()));
            }
            if (use.nonunique() && !target.nonunique()) {
                Token at = use.at();
                errors.add(new SyntaxError(at.getLine(), at.getCharPositionInLine(),
                    "'" + use.target() + "': Subsetting/redefining feature cannot be nonunique if subsetted/redefined "
                        + "feature is unique. Mark '" + use.target() + "' nonunique too, or drop nonunique here "
                        + "(KerML 7.3.4.4, validateSubsettingUniquenessConformance)", use.target()));
            }
        }
        errors.addAll(parameterDirections(types));
        for (ParserRuleContext end : flowEnds) {
            // KerML 7.4.10.3: a flow names the output and input features, and connects the features that own them
            if (end.getText().matches("[A-Za-z_][A-Za-z0-9_]*")) {
                Token at = end.getStart();
                errors.add(new SyntaxError(at.getLine(), at.getCharPositionInLine(),
                    "Cannot identify flow end (use dot notation): '" + end.getText() + "' has no owning feature for the flow to "
                        + "connect. Write the feature that holds it first, as in ship.hold (KerML 7.4.10.3, validateFlowEndSubsetting)",
                    end.getText()));
            }
        }
        connectorEnds.addAll(flowEnds);
        if (!userImports[0]) {
            for (ParserRuleContext end : connectorEnds) {
                String text = end.getText();
                if (!text.matches("[A-Za-z_][A-Za-z0-9_]*(\\.[A-Za-z_][A-Za-z0-9_]*)*")) {
                    continue;
                }
                if (!text.contains(".") && typeNames.contains(text) && !featureNames.contains(text) && !LIBRARY_NAMES.contains(text)) {
                    Token at = end.getStart();
                    errors.add(new SyntaxError(at.getLine(), at.getCharPositionInLine(),
                        "Couldn't resolve reference to Feature '" + text + "': '" + text + "' is a type, and a connector "
                            + "or succession end names a feature (KerML 7.4.6.1). Declare a feature of type '" + text
                            + "' and connect that", text));
                    continue;
                }
                for (String n : text.split("\\.")) {
                    if (!declaredNames.contains(n) && !LIBRARY_NAMES.contains(n)) {
                        Token at = end.getStart();
                        errors.add(new SyntaxError(at.getLine(), at.getCharPositionInLine(),
                            "Couldn't resolve reference to Feature '" + n + "': no feature of that name is declared, "
                                + "so this end of the connector or succession names nothing (KerML 7.4.6)", n));
                        break;
                    }
                }
            }
        }
        if (!userImports[0]) {
            for (SysMLv2Parser.QualifiedNameContext inv : invocations) {
                String n = unquote(inv.getText());
                if (n.contains("::") || declaredNames.contains(n) || imported.contains(n)) {
                    continue;
                }
                Token at = inv.getStart();
                List<String> homes = LIBRARY_MEMBERS.entrySet().stream().filter(e -> e.getValue().contains(n))
                    .map(Map.Entry::getKey).sorted().toList();
                // A sequence function is the usual meaning of a name the collection functions share
                String pick = homes.contains("SequenceFunctions") ? "SequenceFunctions" : homes.isEmpty() ? null : homes.get(0);
                String hint = pick == null ? "" : ". The library declares it in " + String.join(", ", homes)
                    + ": write " + pick + "::" + n + ", or import that package, as in 'private import " + pick + "::*;'";
                errors.add(new SyntaxError(at.getLine(), at.getCharPositionInLine(),
                    "Couldn't resolve reference to Element '" + n + "': no function of that name is declared or "
                        + "imported" + hint + " (KerML 7.4.9)", n));
            }
        }
        for (Object[] a : assocChecks) {
            SysMLv2Parser.DeclarationNameContext dn = (SysMLv2Parser.DeclarationNameContext) a[0];
            if (assocEnds.getOrDefault((String) a[1], 0) < 2) {
                Token at = dn.getStart();
                errors.add(new SyntaxError(at.getLine(), at.getCharPositionInLine(),
                    "Must have at least two related elements: the association '" + dn.getText()
                        + "' needs two end features, one for each thing it links (KerML 7.4.5.1, "
                        + "validateAssociationRelatedTypes)", dn.getText()));
            }
        }
        for (Object[] c : naryConnectors) {
            SysMLv2Parser.ConnectorDefinitionContext con = (SysMLv2Parser.ConnectorDefinitionContext) c[0];
            java.util.regex.Matcher m = java.util.regex.Pattern.compile("^:([A-Za-z_][A-Za-z0-9_]*)")
                .matcher(con.featureRelationships().getText());
            if (!m.find()) {
                continue;
            }
            String type = resolve(m.group(1), (List<String>) c[1], assocEnds);
            if (type != null && assocEnds.get(type) == 2) {
                Token at = con.connectionEnd(2).getStart();
                errors.add(new SyntaxError(at.getLine(), at.getCharPositionInLine(),
                    "Cannot have more than two ends: the connector is typed by the binary association '" + m.group(1)
                        + "', so it links exactly two features (KerML 7.4.6.2, validateConnectorBinarySpecialization)",
                    con.connectionEnd(2).getText()));
            }
        }
        for (Object[] q : qualifiedEnds) {
            ParserRuleContext end = (ParserRuleContext) q[0];
            String text = end.getText();
            int cut = text.lastIndexOf("::");
            if (cut < 0 || !text.matches("[A-Za-z_][A-Za-z0-9_]*(::[A-Za-z_][A-Za-z0-9_]*)+")) {
                continue;
            }
            List<String> scope = (List<String>) q[1];
            String owner = resolve(text.substring(0, cut), scope, types);
            if (owner == null) {
                continue;
            }
            String inner = String.join("::", scope);
            if (!(inner.equals(owner) || inner.startsWith(owner + "::"))) {
                Token at = end.getStart();
                errors.add(new SyntaxError(at.getLine(), at.getCharPositionInLine(),
                    "'" + text + "': Must be an accessible feature (use dot notation for nesting). '"
                        + text.substring(cut + 2) + "' belongs to each " + text.substring(0, cut) + ", and this "
                        + "connector is not inside one (KerML 7.4.6.1, validateSubsettingFeaturingTypes)", text));
            }
        }
        if (!userImports[0]) {
            for (SysMLv2Parser.NameContext arrow : arrows) {
                String n = unquote(arrow.getText());
                if (declaredNames.contains(n) || imported.contains(n)) {
                    continue;
                }
                Token at = arrow.getStart();
                List<String> homes = LIBRARY_MEMBERS.entrySet().stream().filter(e -> e.getValue().contains(n))
                    .map(Map.Entry::getKey).sorted().toList();
                errors.add(new SyntaxError(at.getLine(), at.getCharPositionInLine(),
                    "Couldn't resolve reference to Element '" + n + "': the function after '->' must be declared or imported"
                        + (homes.isEmpty() ? "" : ". The library declares it in " + String.join(", ", homes)
                        + ": add 'private import " + homes.get(0) + "::" + n + ";'") + " (KerML 7.4.9)", n));
            }
        }
        return errors;
    }

    /**
     * A behavior or function that specializes one behavior declared in the file: its owned parameters redefine the
     * general behavior's parameters in order, and each must keep the direction (KerML 7.4.7.2, p. 52: "The redefining
     * parameters shall have the same direction as the redefined parameters"). Pilot:
     * validateRedefinitionDirectionConformance.
     */
    private static List<SyntaxError> parameterDirections(Map<String, TypeDecl> types) {
        List<SyntaxError> errors = new ArrayList<>();
        for (TypeDecl decl : types.values()) {
            if (!decl.behavior() || decl.supers().size() != 1 || decl.params().isEmpty()) {
                continue;
            }
            String sup = decl.supers().get(0);
            String resolved = sup.contains(".") ? null : resolve(sup, decl.enclosing(), types);
            TypeDecl general = resolved == null ? null : types.get(resolved);
            if (general == null || !general.behavior()) {
                continue;
            }
            for (int i = 0; i < decl.params().size() && i < general.params().size(); i++) {
                Param own = decl.params().get(i);
                Param redefined = general.params().get(i);
                if (own.explicit() || own.direction().equals(redefined.direction())) {
                    continue;
                }
                Token at = own.at();
                errors.add(new SyntaxError(at.getLine(), at.getCharPositionInLine(),
                    "'" + (own.name() == null ? own.direction() : own.name()) + "': Redefining feature must have a "
                        + "compatible direction. Parameter " + (i + 1) + " redefines the " + redefined.direction()
                        + " parameter '" + redefined.name() + "' of " + sup + ", so it must be " + redefined.direction()
                        + " too (KerML 7.4.7.2, validateRedefinitionDirectionConformance)",
                    own.name() == null ? own.direction() : own.name()));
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
            boolean varOrConst = "var".equals(w) || "const".equals(w);
            if (clash == null && (varOrConst && run.contains("portion")
                || "portion".equals(w) && (run.contains("var") || run.contains("const")))) {
                String other = "portion".equals(w) ? (run.contains("var") ? "var" : "const") : w;
                errors.add(new SyntaxError(t.getLine(), t.getCharPositionInLine(),
                    "'" + w + "': A portion cannot be variable. Portions cannot be var or const: drop " + other
                        + ", or drop portion (KerML 7.3.4.2, validateFeaturePortionNotVariable)", w));
            }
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
    private static Flags findFeature(Use use, Map<String, TypeDecl> types) {
        String target = use.target();
        if (target.contains("::")) {
            int i = target.lastIndexOf("::");
            String typePath = resolve(target.substring(0, i), use.scope(), types);
            return typePath == null ? null : inherited(typePath, target.substring(i + 2), types, true);
        }
        return inherited(use.owner(), target, types, !use.redefines());
    }

    private static Flags inherited(String typePath, String name, Map<String, TypeDecl> types, boolean includeSelf) {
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

    /**
     * The feature property keywords in front of a feature declaration ({@code var}, {@code const}, {@code portion},
     * ...), whether the parser put them inside the declaration's rule or in an enclosing one.
     */
    private static Set<String> prefixWords(ParserRuleContext ctx, TokenStream tokens) {
        Set<String> words = new HashSet<>();
        int start = ctx.getStart().getTokenIndex();
        for (int i = start - 1; i >= 0; i--) {
            Token t = tokens.get(i);
            if (t.getChannel() != Token.DEFAULT_CHANNEL) {
                continue;
            }
            if (!PREFIX_WORDS.contains(t.getText())) {
                break;
            }
            words.add(t.getText());
        }
        for (int i = start; i < tokens.size(); i++) {
            Token t = tokens.get(i);
            if (t.getChannel() != Token.DEFAULT_CHANNEL) {
                continue;
            }
            if (!PREFIX_WORDS.contains(t.getText())) {
                break;
            }
            words.add(t.getText());
        }
        return words;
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

    /** The innermost body around a member: the rule whose name ends in Body. */
    private static ParserRuleContext enclosingBody(ParserRuleContext ctx) {
        ParserRuleContext p = ctx.getParent();
        while (p != null && !SysMLv2Parser.ruleNames[p.getRuleIndex()].endsWith("Body")) {
            p = p.getParent();
        }
        return p == null ? ctx : p;
    }

    private static Map<String, Set<String>> loadLibraryMembers() {
        Map<String, Set<String>> members = new HashMap<>();
        try (InputStream in = FeatureDeclarationCheck.class.getResourceAsStream("kerml-library-members.txt")) {
            if (in == null) {
                return members;
            }
            BufferedReader reader = new BufferedReader(new InputStreamReader(in, StandardCharsets.UTF_8));
            for (String line = reader.readLine(); line != null; line = reader.readLine()) {
                int i = line.indexOf("::");
                if (!line.startsWith("#") && i > 0) {
                    members.computeIfAbsent(line.substring(0, i), k -> new HashSet<>()).add(line.substring(i + 2).trim());
                }
            }
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
        return members;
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
            || ctx instanceof SysMLv2Parser.PrefixedFeatureDeclarationContext
            || ctx instanceof SysMLv2Parser.InParameterContext
            || ctx instanceof SysMLv2Parser.OutParameterContext
            || ctx instanceof SysMLv2Parser.InoutParameterContext) {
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

    /** Whether a type declaration is an occurrence type: TRUE, FALSE, or null when it depends on its supertypes. */
    private static Boolean occurrence(ParserRuleContext ctx) {
        if (ctx instanceof SysMLv2Parser.DatatypeDefinitionContext) {
            return Boolean.FALSE;
        }
        if (ctx instanceof SysMLv2Parser.AssocDefinitionContext) {
            return hasOwnToken(ctx, SysMLv2Lexer.ASSOC_STRUCT) || hasOwnToken(ctx, SysMLv2Lexer.STRUCT);
        }
        if (ctx instanceof SysMLv2Parser.TypeDefinitionContext
            || ctx instanceof SysMLv2Parser.ClassifierDefinitionContext) {
            SysMLv2Parser.TypeRelationshipsContext rels =
                ctx.getRuleContext(SysMLv2Parser.TypeRelationshipsContext.class, 0);
            return rels == null || rels.typeRelationship().isEmpty() ? Boolean.FALSE : null;
        }
        return Boolean.TRUE;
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

    /** The names of the named scopes around a point, outermost first; unnamed scopes are skipped. */
    private static List<String> namedPath(Deque<Scope> stack) {
        List<String> names = new ArrayList<>();
        for (java.util.Iterator<Scope> it = stack.descendingIterator(); it.hasNext(); ) {
            Scope s = it.next();
            if (s.name() != null && s.kind() != Kind.OTHER) {
                for (String part : s.name().split("::")) {
                    names.add(part);
                }
            }
        }
        return names;
    }

    /** The 'end' keywords directly in a body, not in nested bodies: the owned association ends. */
    private static int endCount(SysMLv2Parser.DefinitionBodyContext body, TokenStream tokens) {
        if (body == null || body.getStart() == null || body.getStop() == null) {
            return 0;
        }
        int depth = 0;
        int count = 0;
        for (int i = body.getStart().getTokenIndex(); i <= body.getStop().getTokenIndex(); i++) {
            Token t = tokens.get(i);
            if (t.getChannel() != Token.DEFAULT_CHANNEL) {
                continue;
            }
            if ("{".equals(t.getText())) {
                depth++;
            } else if ("}".equals(t.getText())) {
                depth--;
            } else if (depth == 1 && "end".equals(t.getText())) {
                count++;
            }
        }
        return count;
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
