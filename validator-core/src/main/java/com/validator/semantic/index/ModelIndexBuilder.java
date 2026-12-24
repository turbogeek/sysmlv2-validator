package com.validator.semantic.index;

import com.validator.parser.SysMLv2Parser;
import org.antlr.v4.runtime.ParserRuleContext;
import org.antlr.v4.runtime.Token;
import org.antlr.v4.runtime.misc.Interval;
import org.antlr.v4.runtime.tree.ParseTree;
import org.antlr.v4.runtime.tree.TerminalNode;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Builds the name-resolution index of one file from its parse tree.
 *
 * <p>An element is any rule that declares a name (a declaration or usage name, a package, an alias,
 * an enumeration literal) or that has a body without a name (an anonymous element). A feature without
 * a name that redefines another ({@code attribute :>> mass = 5;}) is an anonymous element too. Names
 * written in an element's header (its typing, specializations, redefinitions) are resolved from the
 * owning namespace; names in its body are resolved from the element itself.</p>
 *
 * <p>With {@code collectSites} the builder also records the names that the validator must resolve:
 * import targets, typings, specializations of definitions and metadata annotations.</p>
 */
public final class ModelIndexBuilder {

    /** Elements and reference sites of one file. */
    public static final class Result {
        private final List<IndexedElement> elements;
        private final List<ReferenceSite> sites;
        private final List<NameUse> uses;
        private final Map<IndexedElement.ImportRecord, int[]> importSpans;
        private final List<ConnectorSite> connectors;
        private final List<ConnectedEnds> connectedEnds;

        Result(List<IndexedElement> elements, List<ReferenceSite> sites, List<NameUse> uses,
                Map<IndexedElement.ImportRecord, int[]> importSpans, List<ConnectorSite> connectors,
                List<ConnectedEnds> connectedEnds) {
            this.elements = elements;
            this.sites = sites;
            this.uses = uses;
            this.importSpans = importSpans;
            this.connectors = connectors;
            this.connectedEnds = connectedEnds;
        }

        /** Connection, interface and allocation usages with what they connect (with {@code collectSites}). */
        List<ConnectedEnds> getConnectedEnds() { return connectedEnds; }

        /** Typed connection and interface usages and the feature chains they connect (with {@code collectSites}). */
        public List<ConnectorSite> getConnectors() { return connectors; }

        public List<IndexedElement> getElements() { return elements; }
        public List<ReferenceSite> getSites() { return sites; }
        /** Every name written in the file outside imports (collected with {@code collectSites}). */
        public List<NameUse> getUses() { return uses; }
        /**
         * Source span of each import declaration of the file, including a visibility keyword written in
         * front of it: {start char index, stop char index (inclusive)}. Collected with {@code collectSites}.
         */
        public Map<IndexedElement.ImportRecord, int[]> getImportSpans() { return importSpans; }
    }

    /** A name written in a file: its segments (up to the first '.'), the namespace it is resolved from. */
    public static final class NameUse {
        private final List<String> segments;
        private final String scope;
        private final boolean global;
        private final int line;
        private final int column;

        NameUse(List<String> segments, String scope, boolean global, int line, int column) {
            this.segments = List.copyOf(segments);
            this.scope = scope;
            this.global = global;
            this.line = line;
            this.column = column;
        }

        public List<String> getSegments() { return segments; }
        public String getScope() { return scope; }
        /** Written with '$::': resolved from the root, never through an import. */
        public boolean isGlobal() { return global; }
        public int getLine() { return line; }
        public int getColumn() { return column; }
    }

    private final String fileKey;
    /** In a .kerml file KerML keywords are reserved, so they are never names. */
    private final boolean kerml;
    private final boolean collectSites;
    private final Map<String, IndexedElement> elements = new LinkedHashMap<>();
    private final List<ReferenceSite> sites = new ArrayList<>();
    private final List<NameUse> uses = new ArrayList<>();
    private final Map<IndexedElement.ImportRecord, int[]> importSpans = new java.util.IdentityHashMap<>();
    private final List<ConnectorSite> connectors = new ArrayList<>();
    private final List<ConnectedEnds> connectedEnds = new ArrayList<>();
    private int anonymousCount;
    /** The last declaration, when it ended without ';' or '}' (its header may continue in the next rule). */
    private IndexedElement unterminated;
    private Token unterminatedStop;

    private ModelIndexBuilder(String fileKey, boolean collectSites) {
        this.fileKey = fileKey;
        this.kerml = fileKey != null && fileKey.endsWith(".kerml");
        this.collectSites = collectSites;
    }

    /**
     * Index a parse tree.
     *
     * @param tree the file's parse tree
     * @param fileKey a name unique to the file, used to keep anonymous elements of different files apart
     * @param collectSites whether to record the names that must resolve
     * @return the file's elements and, if requested, its reference sites
     */
    public static Result build(ParseTree tree, String fileKey, boolean collectSites) {
        ModelIndexBuilder builder = new ModelIndexBuilder(fileKey, collectSites);
        IndexedElement root = new IndexedElement();
        root.qualifiedName = "";
        root.parentName = null;
        root.kind = "Root";
        builder.elements.put("", root);
        builder.visit(tree, "", null);
        // Imports at the root of a file apply to that file only, not to every root namespace:
        // attach them to the file's top-level elements.
        if (!root.imports.isEmpty()) {
            for (IndexedElement e : builder.elements.values()) {
                if ("".equals(e.parentName)) {
                    for (IndexedElement.ImportRecord imp : root.imports) {
                        IndexedElement.ImportRecord copy = new IndexedElement.ImportRecord(imp.target, imp.mode, false);
                        e.imports.add(copy);
                        if (builder.importSpans.containsKey(imp)) {
                            builder.importSpans.put(copy, builder.importSpans.get(imp));
                        }
                    }
                }
            }
            root.imports.clear();
        }
        return new Result(new ArrayList<>(builder.elements.values()), builder.sites, builder.uses, builder.importSpans,
            builder.connectors, builder.connectedEnds);
    }

    // ------------------------------------------------------------------------------------------

    private void visit(ParseTree node, String scope, String headerOwnerKind) {
        if (!(node instanceof ParserRuleContext ctx)) {
            return;
        }
        if (ctx instanceof SysMLv2Parser.ImportDeclarationContext imp) {
            recordImport(imp, scope);
            return;
        }
        if (collectSites) {
            recordUse(ctx, scope);
            recordConnector(ctx, scope);
            recordConnectedEnds(ctx, scope);
        }
        if (collectSites && recordSite(ctx, scope, headerOwnerKind)) {
            return;
        }
        if (ctx instanceof SysMLv2Parser.DocumentationContext || ctx instanceof SysMLv2Parser.CommentContext) {
            return;
        }

        String[] declared = declaredNames(ctx);
        if ((ctx instanceof SysMLv2Parser.AcceptClauseContext || ctx instanceof SysMLv2Parser.AcceptTransitionContext)
                && ctx.getRuleContext(SysMLv2Parser.QualifiedNameContext.class, 0) == null) {
            // 'accept Start then on;' types the payload by Start; only 'accept s : Start' names the payload
            declared = null;
        }
        if (declared != null && misreadAsName(ctx)) {
            declared = declared[1] == null ? null : new String[] {null, declared[1]};
        }
        // An unnamed redefinition ('attribute :>> mass = 5;') is a feature named after what it redefines
        boolean anonymous = declared == null && (hasBody(ctx) || isUnnamedRedefinition(ctx));
        int parameterIndex = recordParameter(ctx, scope, declared);
        if (declared == null && !anonymous) {
            for (int i = 0; i < ctx.getChildCount(); i++) {
                visit(ctx.getChild(i), scope, headerOwnerKind);
            }
            return;
        }

        IndexedElement continued = continuedDeclaration(ctx, scope, declared);
        IndexedElement crossOf = continued == null ? crossFeatureOwner(ctx, scope, declared) : null;
        unterminated = null;
        if (crossOf != null) {
            scope = crossOf.qualifiedName;
        }
        if (continued != null) {
            // The redefinition continues the previous declaration's header: collect it there
            collectHeaderAndBody(ctx, continued, scope);
            return;
        }

        IndexedElement element = new IndexedElement();
        String segment = anonymous || declared[0] == null && declared[1] == null
            ? "$anon@" + fileKey + "#" + (++anonymousCount)
            : (declared[0] != null ? declared[0] : declared[1]);
        element.name = anonymous ? null : declared[0];
        element.shortName = anonymous ? null : declared[1];
        element.parentName = scope;
        element.qualifiedName = scope.isEmpty() ? segment : scope + "::" + segment;
        element.kind = kindOf(ctx);
        Token at = nameToken(ctx);
        element.line = at.getLine();
        element.column = at.getCharPositionInLine();
        element.parameter = isParameter(ctx);
        element.direction = directionOf(ctx);
        element.parameterIndex = parameterIndex;
        element.reference = ctx instanceof SysMLv2Parser.OccurrenceUsageContext occurrence
            && occurrence.EVENT() != null && occurrence.OCCURRENCE() == null;
        element.isPrivate = isPrivate(ctx);
        element.compositeAction = isCompositeAction(ctx, element);
        if (ctx instanceof SysMLv2Parser.AliasDeclarationContext alias && alias.qualifiedName() != null) {
            element.aliasTarget = segments(alias.qualifiedName());
        }
        IndexedElement existing = elements.get(element.qualifiedName);
        if (existing == null) {
            elements.put(element.qualifiedName, element);
        } else {
            // A second member with the same name in the same namespace: kept as one record, noted for the
            // name-collision check
            existing.redeclarations.add(new IndexedElement.Declaration(element.line, element.column, element.kind));
            element = existing;
        }
        collectHeaderAndBody(ctx, element, scope);
        Token stop = ctx.getStop();
        if (stop != null && stop.getType() != SysMLv2Parser.SEMICOLON && stop.getType() != SysMLv2Parser.RBRACE
                && element.declaresFeature()) {
            unterminated = element;
            unterminatedStop = stop;
        }
    }

    /**
     * The end feature whose cross feature this declaration is. The grammar can end {@code end inCart1 [0..1]
     * item cart : ShoppingCart[1];} after the end's name, so {@code item cart ...} parses as a separate member;
     * in KerML it is owned by the end feature, not by the end's owner.
     */
    private IndexedElement crossFeatureOwner(ParserRuleContext ctx, String scope, String[] declared) {
        Token start = ctx.getStart();
        if (unterminated == null || declared == null || !"EndUsage".equals(unterminated.kind)
                || !scope.equals(unterminated.parentName) || start == null || start.getInputStream() == null
                || start.getStartIndex() <= unterminatedStop.getStopIndex()) {
            return null;
        }
        String between = start.getInputStream()
            .getText(Interval.of(unterminatedStop.getStopIndex() + 1, start.getStartIndex() - 1));
        return between.isBlank() ? unterminated : null;
    }

    /**
     * Note a directed parameter, named or not, on its owner: parameters redefine by position.
     *
     * @return the parameter's position, or -1 if the declaration is not a directed parameter
     */
    private int recordParameter(ParserRuleContext ctx, String scope, String[] declared) {
        String name = ctx.getClass().getSimpleName();
        if (!name.endsWith("UsageContext") && !name.endsWith("ParameterContext") || directionOf(ctx) == null) {
            return -1;
        }
        IndexedElement owner = elements.get(scope);
        if (owner == null) {
            return -1;
        }
        owner.parameterNames.add(declared == null ? "" : declared[0] != null ? declared[0]
            : declared[1] != null ? declared[1] : "");
        return owner.parameterNames.size() - 1;
    }

    /**
     * The declaration that an unnamed redefinition continues. The grammar can end a declaration that has no
     * ';' or body early ({@code ref constraint self : ConstraintCheck :>> BooleanEvaluation::self;} parses as
     * {@code self : ConstraintCheck} followed by {@code :>> BooleanEvaluation::self;}); the two are one
     * declaration when only whitespace separates them.
     */
    private IndexedElement continuedDeclaration(ParserRuleContext ctx, String scope, String[] declared) {
        Token start = ctx.getStart();
        if (unterminated == null || declared != null || !scope.equals(unterminated.parentName) || start == null
                || start.getType() != SysMLv2Parser.REDEFINES_OP && start.getType() != SysMLv2Parser.REDEFINES) {
            return null;
        }
        if (start.getInputStream() == null || start.getStartIndex() <= unterminatedStop.getStopIndex()) {
            return null;
        }
        String between = start.getInputStream()
            .getText(Interval.of(unterminatedStop.getStopIndex() + 1, start.getStartIndex() - 1));
        return between.isBlank() ? unterminated : null;
    }

    private void collectHeaderAndBody(ParserRuleContext ctx, IndexedElement element, String scope) {
        for (int i = 0; i < ctx.getChildCount(); i++) {
            ParseTree child = ctx.getChild(i);
            if (isBody(child)) {
                visit(child, element.qualifiedName, null);
            } else {
                if (child instanceof SysMLv2Parser.QualifiedNameContext q && i > 0
                        && isRedefinesToken(ctx.getChild(i - 1))) {
                    // 'attribute redefines mass = 5;' and 'feature redefines f;' name the feature directly
                    element.supertypes.add(segments(q));
                    element.redefines.add(segments(q));
                }
                collectSupertypes(child, element);
                referenceSubsetting(ctx, i, element);
                visit(child, scope, element.kind);
            }
        }
    }

    /**
     * The referenced feature of a reference form ({@code render DiagramInterchange::asRegularNode { ... }},
     * {@code perform a { ... }}, {@code exhibit s { ... }}, {@code satisfy r { ... }}, {@code include u { ... }},
     * {@code assert c { ... }}, {@code verify r { ... }}). The usage subsets the referenced feature (reference
     * subsetting), so it inherits its members: {@code :>> height} in the render body redefines the rendering's
     * height. A reference that is not a plain name makes the supertypes unknown.
     */
    private static void referenceSubsetting(ParserRuleContext ctx, int index, IndexedElement element) {
        boolean referenceForm = ctx instanceof SysMLv2Parser.RenderStatementContext
            || ctx instanceof SysMLv2Parser.PerformUsageContext
            || ctx instanceof SysMLv2Parser.ExhibitUsageContext
            || ctx instanceof SysMLv2Parser.SatisfyRequirementContext
            || ctx instanceof SysMLv2Parser.IncludeUsageContext
            || ctx instanceof SysMLv2Parser.VerifyRequirementContext
            || ctx instanceof SysMLv2Parser.ConstraintUsageContext;
        if (!referenceForm) {
            return;
        }
        ParseTree child = ctx.getChild(index);
        ParseTree previous = index > 0 ? ctx.getChild(index - 1) : null;
        if (!(previous instanceof TerminalNode)) {
            return;
        }
        int prevType = ((TerminalNode) previous).getSymbol().getType();
        boolean afterKeyword = prevType == SysMLv2Parser.RENDER || prevType == SysMLv2Parser.PERFORM
            || prevType == SysMLv2Parser.EXHIBIT || prevType == SysMLv2Parser.SATISFY
            || prevType == SysMLv2Parser.INCLUDE || prevType == SysMLv2Parser.VERIFY
            || prevType == SysMLv2Parser.ASSERT || prevType == SysMLv2Parser.NOT;
        if (!afterKeyword) {
            return;
        }
        List<String> segs = null;
        if (child instanceof TerminalNode t && t.getSymbol().getType() == SysMLv2Parser.ID) {
            segs = List.of(t.getText());
        } else if (child instanceof SysMLv2Parser.QualifiedNameContext q) {
            segs = segments(q);
        } else if (child instanceof SysMLv2Parser.FeatureChainContext f) {
            if (f.DOT().isEmpty()) {
                segs = new ArrayList<>();
                for (SysMLv2Parser.NameContext n : f.name()) {
                    segs.add(normalize(n.getText()));
                }
            }
        } else if (child instanceof SysMLv2Parser.ExpressionContext e) {
            SysMLv2Parser.QualifiedNameContext q = soleQualifiedName(e);
            if (q != null) {
                segs = segments(q);
            }
        } else {
            return;
        }
        if (segs == null) {
            element.opaqueSupertypes = true;
        } else {
            element.supertypes.add(segs);
        }
    }

    /** The qualified name an expression consists of, or null if it is anything else. */
    private static SysMLv2Parser.QualifiedNameContext soleQualifiedName(ParserRuleContext e) {
        ParserRuleContext node = e;
        while (true) {
            if (node instanceof SysMLv2Parser.QualifiedNameContext q) {
                return q;
            }
            ParserRuleContext only = null;
            for (int i = 0; i < node.getChildCount(); i++) {
                ParseTree c = node.getChild(i);
                if (c instanceof ParserRuleContext r) {
                    if (only != null) {
                        return null;
                    }
                    only = r;
                } else {
                    return null;
                }
            }
            if (only == null || only.getStart() != e.getStart() || only.getStop() != e.getStop()) {
                return null;
            }
            node = only;
        }
    }

    /** Declared name and short name, or null if the rule declares no name. */
    private static String[] declaredNames(ParserRuleContext ctx) {
        if (ctx instanceof SysMLv2Parser.PackageDeclarationContext p) {
            return new String[] {lastName(p.qualifiedName()), shortName(p.shortName())};
        }
        if (ctx instanceof SysMLv2Parser.LibraryPackageDeclarationContext p) {
            return new String[] {lastName(p.qualifiedName()), shortName(p.shortName())};
        }
        if (ctx instanceof SysMLv2Parser.NamespaceDeclarationContext p) {
            return new String[] {lastName(p.qualifiedName()), shortName(p.shortName())};
        }
        if (ctx instanceof SysMLv2Parser.AliasDeclarationContext a) {
            SysMLv2Parser.AliasNameContext an = a.aliasName();
            return an == null ? null : new String[] {an.name() == null ? null : normalize(an.name().getText()),
                shortName(an.shortName())};
        }
        if (ctx instanceof SysMLv2Parser.EnumMemberContext e) {
            return e.name() == null ? null : new String[] {normalize(e.name().getText()), null};
        }
        if (ctx instanceof SysMLv2Parser.SimpleParameterContext p && p.ID() != null) {
            return new String[] {p.ID().getText(), null};
        }
        for (int i = 0; i < ctx.getChildCount(); i++) {
            ParseTree child = ctx.getChild(i);
            if (child instanceof SysMLv2Parser.DeclarationNameContext d) {
                return new String[] {d.name() == null ? null : normalize(d.name().getText()), shortName(d.shortName())};
            }
            if (child instanceof SysMLv2Parser.UsageNameContext u) {
                return new String[] {u.name() == null ? null : normalize(u.name().getText()), shortName(u.shortName())};
            }
        }
        return null;
    }

    private static boolean hasBody(ParserRuleContext ctx) {
        for (int i = 0; i < ctx.getChildCount(); i++) {
            ParseTree child = ctx.getChild(i);
            if (child instanceof ParserRuleContext c && c.getClass().getSimpleName().endsWith("BodyContext")
                    && !(c instanceof SysMLv2Parser.DocumentationBodyContext)
                    && c.getChildCount() > 1) {
                return true;
            }
        }
        return false;
    }

    /**
     * A declared name that the grammar's choice of alternative gives to a keyword or to the first name of
     * a statement:
     * <ul>
     *   <li>in KerML, {@code feature redefines self : T;}, {@code inv { ... }} and {@code step :> s;} are
     *       unnamed features introduced by a keyword, but parse as a feature named after the keyword;</li>
     *   <li>{@code succession a then b;} parses as a succession named {@code a} with nothing else,
     *       followed by a separate {@code then b;}.</li>
     * </ul>
     */
    private boolean misreadAsName(ParserRuleContext ctx) {
        if (kerml && ctx instanceof SysMLv2Parser.ImplicitFeatureDeclarationContext f
                && f.declarationName() != null && f.declarationName().name() != null) {
            SysMLv2Parser.NameContext n = f.declarationName().name();
            return n.kermlOnlyKeyword() != null && n.getStart() == f.getStart();
        }
        if (ctx instanceof SysMLv2Parser.SuccessionUsageContext succession && succession.usageName() != null) {
            return succession.featureRelationships() == null && succession.successionEndpoints() == null
                && succession.successionFlowOf() == null && succession.usageBody() == null
                && succession.SEMICOLON() == null;
        }
        return false;
    }

    /** A member declared 'private', which specializations do not inherit. */
    private static boolean isPrivate(ParserRuleContext ctx) {
        ParserRuleContext owner = ctx.getParent() instanceof SysMLv2Parser.MemberContext m ? m : ctx;
        if (owner.getParent() instanceof SysMLv2Parser.NamespaceBodyElementContext nbe && nbe.visibility() != null) {
            return nbe.visibility().PRIVATE() != null;
        }
        if (ctx instanceof SysMLv2Parser.EnumMemberContext e && e.visibility() != null) {
            return e.visibility().PRIVATE() != null;
        }
        return false;
    }

    /** A feature declared without a name whose header redefines a feature, e.g. {@code :>> mass = 5;}. */
    private static boolean isUnnamedRedefinition(ParserRuleContext ctx) {
        boolean feature = ctx.getParent() instanceof SysMLv2Parser.MemberContext
            || ctx instanceof SysMLv2Parser.ImplicitFeatureDeclarationContext
            || ctx instanceof SysMLv2Parser.AnonymousRedefinesContext
            || ctx instanceof SysMLv2Parser.SimpleFeatureContext
            || ctx instanceof SysMLv2Parser.InParameterContext
            || ctx instanceof SysMLv2Parser.OutParameterContext
            || ctx instanceof SysMLv2Parser.InoutParameterContext
            || ctx instanceof SysMLv2Parser.ReturnFeatureContext;
        if (!feature) {
            return false;
        }
        for (int i = 0; i < ctx.getChildCount(); i++) {
            ParseTree child = ctx.getChild(i);
            if (isRedefinesToken(child) || child instanceof SysMLv2Parser.RedefinedListContext) {
                return true;
            }
            if (child instanceof SysMLv2Parser.FeatureRelationshipsContext rels) {
                for (SysMLv2Parser.FeatureRelationshipContext rel : rels.featureRelationship()) {
                    if (rel.typeRelationship() != null && rel.typeRelationship().redefinesClause() != null) {
                        return true;
                    }
                }
            }
            if (child instanceof SysMLv2Parser.TypeRelationshipsContext rels) {
                for (SysMLv2Parser.TypeRelationshipContext rel : rels.typeRelationship()) {
                    if (rel.redefinesClause() != null) {
                        return true;
                    }
                }
            }
        }
        return false;
    }

    private static boolean isRedefinesToken(ParseTree node) {
        if (node instanceof TerminalNode t) {
            int type = t.getSymbol().getType();
            return type == SysMLv2Parser.REDEFINES || type == SysMLv2Parser.REDEFINES_OP;
        }
        return false;
    }

    /**
     * Parameters and connector ends: features that redefine the general type's parameters (or ends) by
     * position rather than by name.
     */
    private static boolean isParameter(ParserRuleContext ctx) {
        if (ctx instanceof SysMLv2Parser.InParameterContext
                || ctx instanceof SysMLv2Parser.OutParameterContext
                || ctx instanceof SysMLv2Parser.InoutParameterContext
                || ctx instanceof SysMLv2Parser.ReturnFeatureContext
                || ctx instanceof SysMLv2Parser.SubjectDeclarationContext
                || ctx instanceof SysMLv2Parser.ObjectiveRequirementContext
                || ctx instanceof SysMLv2Parser.ActorUsageContext
                || ctx instanceof SysMLv2Parser.StakeholderUsageContext
                || ctx instanceof SysMLv2Parser.EndUsageContext) {
            return true;
        }
        if (ctx instanceof SysMLv2Parser.SimpleParameterContext p) {
            return p.SUBJECT() != null || p.OBJECTIVE() != null;
        }
        for (int i = 0; i < ctx.getChildCount(); i++) {
            if (ctx.getChild(i) instanceof SysMLv2Parser.DirectionPrefixContext) {
                return true;
            }
        }
        if (ctx.getParent() instanceof SysMLv2Parser.MemberContext member && member.prefixes() != null) {
            for (SysMLv2Parser.FeaturePrefixContext prefix : member.prefixes().featurePrefix()) {
                if (prefix.directionPrefix() != null
                        || prefix.usagePrefix() != null && prefix.usagePrefix().END() != null) {
                    return true;
                }
            }
        }
        return false;
    }

    /** The direction of a directed parameter ("in", "out" or "inout"), or null. */
    private static String directionOf(ParserRuleContext ctx) {
        if (ctx instanceof SysMLv2Parser.InParameterContext) {
            return "in";
        }
        if (ctx instanceof SysMLv2Parser.OutParameterContext) {
            return "out";
        }
        if (ctx instanceof SysMLv2Parser.InoutParameterContext) {
            return "inout";
        }
        for (int i = 0; i < ctx.getChildCount(); i++) {
            if (ctx.getChild(i) instanceof SysMLv2Parser.DirectionPrefixContext d) {
                return d.getText();
            }
        }
        if (ctx.getParent() instanceof SysMLv2Parser.MemberContext member && member.prefixes() != null) {
            for (SysMLv2Parser.FeaturePrefixContext prefix : member.prefixes().featurePrefix()) {
                if (prefix.directionPrefix() != null) {
                    return prefix.directionPrefix().getText();
                }
            }
        }
        return null;
    }

    /** The token that names a declaration (its name or short name), else the declaration's first token. */
    private static Token nameToken(ParserRuleContext ctx) {
        for (int i = 0; i < ctx.getChildCount(); i++) {
            ParseTree child = ctx.getChild(i);
            if (child instanceof SysMLv2Parser.DeclarationNameContext
                    || child instanceof SysMLv2Parser.UsageNameContext
                    || child instanceof SysMLv2Parser.AliasNameContext
                    || child instanceof SysMLv2Parser.NameContext
                    || child instanceof SysMLv2Parser.QualifiedNameContext
                        && !(i > 0 && isRedefinesToken(ctx.getChild(i - 1)))) {
                return ((ParserRuleContext) child).getStart();
            }
        }
        return ctx.getStart();
    }

    private static boolean isBody(ParseTree child) {
        if (!(child instanceof ParserRuleContext c)) {
            return false;
        }
        String n = c.getClass().getSimpleName();
        return (n.endsWith("BodyContext") && !(c instanceof SysMLv2Parser.DocumentationBodyContext))
            || n.endsWith("BodyElementContext")
            || c instanceof SysMLv2Parser.StatementContext
            || c instanceof SysMLv2Parser.NamespaceBodyElementContext;
    }

    private static String kindOf(ParserRuleContext ctx) {
        String n = ctx.getClass().getSimpleName();
        return n.endsWith("Context") ? n.substring(0, n.length() - "Context".length()) : n;
    }

    /**
     * Typings, specializations, subsettings, redefinitions and references in an element's header, and the
     * text of its typing, multiplicity and value.
     */
    private void collectSupertypes(ParseTree node, IndexedElement element) {
        if (!(node instanceof ParserRuleContext ctx) || isBody(ctx) || declaredNames(ctx) != null) {
            return;
        }
        if (ctx instanceof SysMLv2Parser.ExpressionContext) {
            return;
        }
        if (ctx instanceof SysMLv2Parser.ValueInitContext || ctx instanceof SysMLv2Parser.TupleOrValueInitContext
                || ctx instanceof SysMLv2Parser.ParameterValueInitContext) {
            if (element.valueText == null) {
                element.valueText = valueText(ctx);
            }
            return;
        }
        if (ctx instanceof SysMLv2Parser.MultiplicityClauseContext
                && !(ctx.getParent() instanceof SysMLv2Parser.ConnectionEndContext)) {
            if (element.multiplicityText == null) {
                element.multiplicityText = ctx.getText();
            }
            return;
        }
        if (ctx instanceof SysMLv2Parser.TypingClauseContext typing) {
            StringBuilder text = new StringBuilder(element.typeText == null ? "" : element.typeText + ", ");
            for (int i = 0; i < typing.getChildCount(); i++) {
                ParseTree child = typing.getChild(i);
                if (child instanceof TerminalNode t && t.getSymbol().getType() == SysMLv2Parser.TILDE) {
                    text.append('~');
                } else if (child instanceof SysMLv2Parser.QualifiedNameContext q) {
                    text.append(q.getText());
                } else if (child instanceof TerminalNode t && t.getSymbol().getType() == SysMLv2Parser.COMMA) {
                    text.append(", ");
                }
            }
            element.typeText = text.toString();
        }
        boolean redefinition = ctx instanceof SysMLv2Parser.RedefinesClauseContext
            || ctx instanceof SysMLv2Parser.RedefinedListContext;
        boolean clause = redefinition
            || ctx instanceof SysMLv2Parser.TypingClauseContext
            || ctx instanceof SysMLv2Parser.SpecializesClauseContext
            || ctx instanceof SysMLv2Parser.SubsetsClauseContext
            || ctx instanceof SysMLv2Parser.ReferencesClauseContext
            || ctx instanceof SysMLv2Parser.ConjugatesClauseContext;
        if (clause) {
            for (int i = 0; i < ctx.getChildCount(); i++) {
                ParseTree child = ctx.getChild(i);
                List<String> segs = null;
                if (child instanceof SysMLv2Parser.QualifiedNameContext q) {
                    segs = segments(q);
                } else if (child instanceof SysMLv2Parser.FeatureChainContext f) {
                    if (f.DOT().isEmpty()) {
                        segs = new ArrayList<>();
                        for (SysMLv2Parser.NameContext n : f.name()) {
                            segs.add(normalize(n.getText()));
                        }
                    } else {
                        element.opaqueSupertypes = true;
                    }
                }
                if (segs != null) {
                    element.supertypes.add(segs);
                    if (redefinition) {
                        element.redefines.add(segs);
                    }
                }
            }
            return;
        }
        for (int i = 0; i < ctx.getChildCount(); i++) {
            collectSupertypes(ctx.getChild(i), element);
        }
    }

    private static final int MAX_VALUE_TEXT = 60;

    /**
     * The value as written, whitespace collapsed. A long value is shortened and tagged with a hash of the
     * whole value (ignoring whitespace), so two shortened values are equal only if the values are.
     */
    private static String valueText(ParserRuleContext ctx) {
        Token start = ctx.getStart();
        Token stop = ctx.getStop();
        String text;
        if (start == null || stop == null || start.getInputStream() == null
                || stop.getStopIndex() < start.getStartIndex()) {
            text = ctx.getText();
        } else {
            text = start.getInputStream().getText(Interval.of(start.getStartIndex(), stop.getStopIndex()));
        }
        text = text.replaceAll("\\s+", " ").trim();
        if (text.length() <= MAX_VALUE_TEXT) {
            return text;
        }
        String hash = Integer.toHexString(text.replace(" ", "").hashCode());
        return text.substring(0, MAX_VALUE_TEXT - 10) + "... #" + hash;
    }

    private void recordImport(SysMLv2Parser.ImportDeclarationContext imp, String scope) {
        SysMLv2Parser.QualifiedNameWithWildcardContext target = imp.qualifiedNameWithWildcard();
        if (target == null || target.qualifiedName() == null) {
            return;
        }
        List<String> segs = segments(target.qualifiedName());
        String mode = "ELEMENT";
        if (target.DOUBLE_STAR() != null || target.getChildCount() > 3) {
            mode = "RECURSIVE";
        } else if (target.STAR() != null) {
            mode = "MEMBERS";
        }
        boolean isPrivate = imp.visibility() != null && imp.visibility().PRIVATE() != null;
        if (imp.getParent() instanceof SysMLv2Parser.NamespaceBodyElementContext nbe && nbe.visibility() != null) {
            isPrivate = nbe.visibility().PRIVATE() != null;
        }
        IndexedElement owner = elements.get(scope);
        if (owner != null) {
            IndexedElement.ImportRecord record = new IndexedElement.ImportRecord(segs, mode, !isPrivate);
            owner.imports.add(record);
            if (collectSites) {
                ParserRuleContext span = imp.getParent() instanceof SysMLv2Parser.NamespaceBodyElementContext nbe ? nbe : imp;
                importSpans.put(record, new int[] {span.getStart().getStartIndex(), span.getStop().getStopIndex()});
            }
        }
        if (collectSites) {
            Token start = target.getStart();
            sites.add(new ReferenceSite(ReferenceSite.Kind.IMPORT, segs, target.getText(), scope,
                start.getLine(), start.getCharPositionInLine()));
        }
    }

    /**
     * Records the names written in a rule: a qualified name, or the leading '::' segments of a feature
     * chain. Rules that {@link #recordSite} handles without visiting their children are covered too.
     */
    private void recordUse(ParserRuleContext ctx, String scope) {
        if (ctx instanceof SysMLv2Parser.RenderStatementContext render && render.ID() != null) {
            // 'render asNode;' names the rendering with a bare identifier
            addUse(List.of(render.ID().getText()), false, scope, render.ID().getSymbol());
            return;
        }
        if (ctx instanceof SysMLv2Parser.QualifiedNameContext q) {
            addUse(segments(q), q.DOLLAR() != null, scope, q.getStart());
            return;
        }
        if (ctx instanceof SysMLv2Parser.FeatureChainContext f) {
            List<String> segs = new ArrayList<>();
            segs.add(normalize(f.name(0).getText()));
            for (int i = 1; i < f.getChildCount() - 1; i += 2) {
                if (!"::".equals(f.getChild(i).getText())) {
                    break;
                }
                segs.add(normalize(f.getChild(i + 1).getText()));
            }
            addUse(segs, false, scope, f.getStart());
            return;
        }
        if (ctx instanceof SysMLv2Parser.TypingClauseContext
                || ctx instanceof SysMLv2Parser.SpecializesClauseContext
                || ctx instanceof SysMLv2Parser.HashAnnotationContext) {
            for (int i = 0; i < ctx.getChildCount(); i++) {
                if (ctx.getChild(i) instanceof ParserRuleContext c) {
                    recordUse(c, scope);
                }
            }
        }
    }

    private void addUse(List<String> segs, boolean global, String scope, Token start) {
        if (!segs.isEmpty()) {
            uses.add(new NameUse(segs, scope, global, start.getLine(), start.getCharPositionInLine()));
        }
    }

    /** Records reference sites; returns true when the node is fully handled. */
    /**
     * A connection or interface usage typed by a definition and connecting plain feature chains
     * ({@code interface i : I connect a.p to b.q;}): kept for {@link ConnectorEndChecker}.
     */
    private void recordConnector(ParserRuleContext ctx, String scope) {
        SysMLv2Parser.FeatureRelationshipsContext relationships;
        SysMLv2Parser.ConnectionEndpointsContext endpoints;
        if (ctx instanceof SysMLv2Parser.InterfaceUsageContext i) {
            relationships = i.featureRelationships();
            endpoints = i.connectionEndpoints();
        } else if (ctx instanceof SysMLv2Parser.ConnectionUsageContext c) {
            relationships = c.featureRelationships();
            endpoints = c.connectionEndpoints();
        } else {
            return;
        }
        if (relationships == null || endpoints == null) {
            return;
        }
        SysMLv2Parser.TypingClauseContext typing = null;
        for (SysMLv2Parser.FeatureRelationshipContext r : relationships.featureRelationship()) {
            typing = firstTyping(r);
            if (typing != null) {
                break;
            }
        }
        if (typing == null || typing.qualifiedName().size() != 1) {
            return;
        }
        List<List<String>> ends = new ArrayList<>();
        List<String> texts = new ArrayList<>();
        for (SysMLv2Parser.ConnectionEndContext end : endpoints.connectionEnd()) {
            String text = end.expression() == null ? "" : end.expression().getText();
            texts.add(text);
            ends.add(end.name() == null && text.matches("[A-Za-z_][\\w]*(\\.[A-Za-z_][\\w]*)*")
                ? List.of(text.split("\\.")) : null);
        }
        boolean conjugated = typing.TILDE() != null && !typing.TILDE().isEmpty();
        Token at = ctx.getStart();
        connectors.add(new ConnectorSite(segments(typing.qualifiedName(0)), conjugated, ends, texts, scope,
            at.getLine(), at.getCharPositionInLine()));
    }

    /** The connected features of a SysML connection, interface or allocation usage, for the featuring check. */
    private void recordConnectedEnds(ParserRuleContext ctx, String scope) {
        List<SysMLv2Parser.ConnectionEndContext> written = List.of();
        SysMLv2Parser.UsageBodyContext body;
        SysMLv2Parser.FeatureRelationshipsContext relationships;
        if (kerml) {
            return;
        }
        if (ctx instanceof SysMLv2Parser.ConnectionUsageContext c) {
            body = c.usageBody();
            relationships = c.featureRelationships();
            written = c.connectorPart() != null ? c.connectorPart().connectionEnd()
                : c.connectionEndpoints() != null ? c.connectionEndpoints().connectionEnd() : written;
        } else if (ctx instanceof SysMLv2Parser.InterfaceUsageContext i) {
            body = i.usageBody();
            relationships = i.featureRelationships();
            written = i.connectionEndpoints() != null ? i.connectionEndpoints().connectionEnd() : written;
        } else if (ctx instanceof SysMLv2Parser.AllocateUsageContext a) {
            body = a.usageBody();
            relationships = a.featureRelationships();
            written = a.connectorPart() != null ? a.connectorPart().connectionEnd() : written;
        } else {
            return;
        }
        List<ConnectedEnds.End> ends = new ArrayList<>();
        for (SysMLv2Parser.ConnectionEndContext end : written) {
            addConnectedEnd(end.expression(), ends);
        }
        if (body != null) {
            for (SysMLv2Parser.UsageBodyElementContext element : body.usageBodyElement()) {
                addBodyEnd(element, ends);
            }
        }
        if (ends.isEmpty()) {
            return;
        }
        IndexedElement header = new IndexedElement();
        if (relationships != null) {
            collectSupertypes(relationships, header);
        }
        List<List<String>> metadata = new ArrayList<>();
        if (ctx.getParent() instanceof SysMLv2Parser.MemberContext member && member.prefixes() != null) {
            for (SysMLv2Parser.HashAnnotationContext keyword : member.prefixes().hashAnnotation()) {
                metadata.add(segments(keyword.qualifiedName()));
            }
        }
        connectedEnds.add(new ConnectedEnds(scope, header.supertypes, header.opaqueSupertypes, metadata, ends));
    }

    /** The feature that an end in a connector's body references: {@code end ::> a;}, {@code end #cause ::> a;}. */
    private static void addBodyEnd(SysMLv2Parser.UsageBodyElementContext element, List<ConnectedEnds.End> ends) {
        if (element.namespaceBodyElement() == null || element.namespaceBodyElement().member() == null) {
            return;
        }
        SysMLv2Parser.MemberContext member = element.namespaceBodyElement().member();
        ParserRuleContext declaration = (ParserRuleContext) member.getChild(member.getChildCount() - 1);
        if (!isParameter(declaration) || directionOf(declaration) != null) {
            return;
        }
        for (SysMLv2Parser.FeatureRelationshipsContext header
                : declaration.getRuleContexts(SysMLv2Parser.FeatureRelationshipsContext.class)) {
            for (SysMLv2Parser.FeatureRelationshipContext r : header.featureRelationship()) {
                if (r.typeRelationship() != null && r.typeRelationship().referencesClause() != null) {
                    addConnectedEnd((ParserRuleContext) r.typeRelationship().referencesClause().getChild(1), ends);
                }
            }
        }
    }

    private static final Pattern NAME_CHAIN =
        Pattern.compile("([A-Za-z_]\\w*|'(?:[^'\\\\]|\\\\.)*')(?:\\.(?:[A-Za-z_]\\w*|'(?:[^'\\\\]|\\\\.)*'))*");

    private static void addConnectedEnd(ParserRuleContext chain, List<ConnectedEnds.End> ends) {
        Matcher m = NAME_CHAIN.matcher(chain == null ? "" : chain.getText());
        if (m.matches()) {
            Token at = chain.getStart();
            ends.add(new ConnectedEnds.End(normalize(m.group(1)), chain.getText(), at.getLine(),
                at.getCharPositionInLine()));
        }
    }

    /** Whether a declaration is an ActionUsage (or a specialized kind) with isComposite = true. */
    private static boolean isCompositeAction(ParserRuleContext ctx, IndexedElement element) {
        boolean action = ctx instanceof SysMLv2Parser.ActionUsageContext
            || ctx instanceof SysMLv2Parser.StateUsageContext
            || ctx instanceof SysMLv2Parser.CalcUsageContext
            || ctx instanceof SysMLv2Parser.CaseUsageContext
            || ctx instanceof SysMLv2Parser.AnalysisUsageContext
            || ctx instanceof SysMLv2Parser.UseCaseUsageContext
            || ctx instanceof SysMLv2Parser.VerificationUsageContext
            || ctx instanceof SysMLv2Parser.MergeNodeContext
            || ctx instanceof SysMLv2Parser.DecideNodeContext
            || ctx instanceof SysMLv2Parser.ForkNodeContext
            || ctx instanceof SysMLv2Parser.JoinNodeContext
            // A FlowUsage is an ActionUsage (SysML v2 8.3.16.3)
            || ctx instanceof SysMLv2Parser.MessageUsageContext
            || ctx instanceof SysMLv2Parser.FlowConnectionUsageContext
            || ctx instanceof SysMLv2Parser.SuccessionUsageContext succession && succession.FLOW() != null
            // 'then action a;', 'then state s;', 'then merge m;'
            || ctx instanceof SysMLv2Parser.ThenStatementContext then && then.EVENT() == null;
        if (!action || element.parameter || ctx.getParent() instanceof SysMLv2Parser.EntryActionContext
                || ctx.getParent() instanceof SysMLv2Parser.DoActionContext
                || ctx.getParent() instanceof SysMLv2Parser.ExitActionContext) {
            return false;
        }
        if (ctx.getParent() instanceof SysMLv2Parser.MemberContext member && member.prefixes() != null) {
            for (SysMLv2Parser.FeaturePrefixContext prefix : member.prefixes().featurePrefix()) {
                SysMLv2Parser.UsagePrefixContext usage = prefix.usagePrefix();
                if (usage != null && (usage.REF() != null || usage.PORTION() != null || usage.VARIANT() != null)) {
                    return false;
                }
            }
        }
        return true;
    }

    private static SysMLv2Parser.TypingClauseContext firstTyping(ParseTree node) {
        if (node instanceof SysMLv2Parser.TypingClauseContext t) {
            return t;
        }
        for (int i = 0; i < node.getChildCount(); i++) {
            SysMLv2Parser.TypingClauseContext t = firstTyping(node.getChild(i));
            if (t != null) {
                return t;
            }
        }
        return null;
    }

    private boolean recordSite(ParserRuleContext ctx, String scope, String headerOwnerKind) {
        if (ctx instanceof SysMLv2Parser.TypingClauseContext typing) {
            for (SysMLv2Parser.QualifiedNameContext q : typing.qualifiedName()) {
                addSite(ReferenceSite.Kind.TYPE, q, scope);
            }
            return true;
        }
        if (ctx instanceof SysMLv2Parser.SpecializesClauseContext spec && isClassifierKind(headerOwnerKind)) {
            for (SysMLv2Parser.QualifiedNameContext q : spec.qualifiedName()) {
                addSite(ReferenceSite.Kind.SPECIALIZATION, q, scope);
            }
            for (SysMLv2Parser.FeatureChainContext f : spec.featureChain()) {
                if (f.DOT().isEmpty()) {
                    List<String> segs = new ArrayList<>();
                    for (SysMLv2Parser.NameContext n : f.name()) {
                        segs.add(normalize(n.getText()));
                    }
                    Token start = f.getStart();
                    sites.add(new ReferenceSite(ReferenceSite.Kind.SPECIALIZATION, segs, f.getText(), scope,
                        start.getLine(), start.getCharPositionInLine()));
                }
            }
            return true;
        }
        if ((ctx instanceof SysMLv2Parser.SpecializesClauseContext && !isClassifierKind(headerOwnerKind))
                || ctx instanceof SysMLv2Parser.SubsetsClauseContext || ctx instanceof SysMLv2Parser.ReferencesClauseContext) {
            // A usage's ':>' / 'subsets' (subsetting) and '::>' / 'references' (reference subsetting, e.g. the ends of a
            // '#derivation connection'): the subsetted feature, resolved from the usage's namespace; for 'a.b.c' the
            // leading name and the chain after it
            for (int i = 0; i < ctx.getChildCount(); i++) {
                ParseTree c = ctx.getChild(i);
                if (c instanceof SysMLv2Parser.QualifiedNameContext q) {
                    addSite(ReferenceSite.Kind.SUBSETTING, q, scope);
                } else if (c instanceof SysMLv2Parser.FeatureChainContext f) {
                    leadingReference(f, scope, ReferenceSite.Kind.SUBSETTING);
                }
            }
            return true;
        }
        if (ctx instanceof SysMLv2Parser.SatisfyRequirementContext satisfy && satisfy.REQUIREMENT() == null
                && !satisfy.expression().isEmpty()) {
            // 'satisfy r;' / 'satisfy r by x;': the satisfied requirement is referenced by name
            SysMLv2Parser.QualifiedNameContext q = soleQualifiedName(satisfy.expression(0));
            if (q != null) {
                addSite(ReferenceSite.Kind.REFERENCE, q, scope);
            }
            return false;
        }
        if (ctx instanceof SysMLv2Parser.AcceptTransitionContext || ctx instanceof SysMLv2Parser.AcceptClauseContext) {
            // 'accept Start then on;': the payload is typed by Start (OwnedFeatureTyping); 'accept s : Start' names it
            SysMLv2Parser.UsageNameContext un = ctx.getRuleContext(SysMLv2Parser.UsageNameContext.class, 0);
            SysMLv2Parser.QualifiedNameContext typed = ctx.getRuleContext(SysMLv2Parser.QualifiedNameContext.class, 0);
            SysMLv2Parser.FeatureChainContext chain = ctx.getRuleContext(SysMLv2Parser.FeatureChainContext.class, 0);
            if (chain != null && chain.DOT().isEmpty()) {
                // 'accept Start' parses as a feature chain of one or more '::' segments: the payload type
                List<String> segs = new ArrayList<>();
                for (SysMLv2Parser.NameContext n : chain.name()) {
                    segs.add(normalize(n.getText()));
                }
                Token t = chain.getStart();
                sites.add(new ReferenceSite(ReferenceSite.Kind.TYPE, segs, chain.getText(), scope, t.getLine(), t.getCharPositionInLine()));
            } else if (typed != null) {
                addSite(ReferenceSite.Kind.TYPE, typed, scope);
            } else if (un != null && un.name() != null && un.shortName() == null) {
                Token t = un.getStart();
                List<String> segs = List.of(normalize(un.name().getText()));
                sites.add(new ReferenceSite(ReferenceSite.Kind.TYPE, segs, un.getText(), scope, t.getLine(), t.getCharPositionInLine()));
                uses.add(new NameUse(segs, scope, false, t.getLine(), t.getCharPositionInLine()));
            }
            viaSites(ctx, scope);
            return false;
        }
        if ((ctx instanceof SysMLv2Parser.ExhibitUsageContext || ctx instanceof SysMLv2Parser.PerformUsageContext)
                && ctx.getChildCount() > 1 && ctx.getChild(1) instanceof SysMLv2Parser.ExpressionContext e
                && ctx.getRuleContext(SysMLv2Parser.FeatureRelationshipsContext.class, 0) == null) {
            // 'exhibit s;' / 'perform a;': the referenced state or action. With a typing ('perform a : A;') the
            // form is ambiguous in practice (often meant as a declaration), so it is not checked.
            SysMLv2Parser.QualifiedNameContext q = soleQualifiedName(e);
            if (q != null) {
                addSite(ReferenceSite.Kind.REFERENCE, q, scope);
            }
            return false;
        }
        if (ctx instanceof SysMLv2Parser.ConnectionEndContext end && end.expression() != null
                && !(end.getParent() instanceof SysMLv2Parser.SuccessionEndpointsContext)) {
            // 'connect a.p to b.q': the leading name of each end ('a', 'b'); later segments are features of its type
            leadingReference(end.expression(), scope);
            return false;
        }
        if ((ctx instanceof SysMLv2Parser.ValueInitContext || ctx instanceof SysMLv2Parser.ParameterValueInitContext)
                && ctx.getChildCount() == 2 && ctx.getChild(1) instanceof SysMLv2Parser.ExpressionContext e) {
            // 'part :>> heater = heater::coil;': a value that is only a qualified name with '::' names a member
            // (a variant, an enumeration literal); a lone name or an expression is left alone
            SysMLv2Parser.QualifiedNameContext q = soleQualifiedName(e);
            if (q != null && q.name().size() > 1) {
                addSite(ReferenceSite.Kind.VALUE, q, scope);
            }
            return false;
        }
        if (ctx instanceof SysMLv2Parser.NewExpressionContext created && created.qualifiedName() != null) {
            // 'send new Start() via p': the signal type
            addSite(ReferenceSite.Kind.TYPE, created.qualifiedName(), scope);
            return false;
        }
        if (ctx instanceof SysMLv2Parser.DoActionClauseContext || ctx instanceof SysMLv2Parser.EffectClauseContext
                || ctx instanceof SysMLv2Parser.SendStatementContext || ctx instanceof SysMLv2Parser.SendUsageContext) {
            viaSites(ctx, scope);
            return false;
        }
        if (ctx instanceof SysMLv2Parser.MetadataAnnotationContext meta && !meta.qualifiedName().isEmpty()) {
            addSite(ReferenceSite.Kind.METADATA, meta.qualifiedName(0), scope);
            return false;
        }
        if (ctx instanceof SysMLv2Parser.HashAnnotationContext hash && hash.qualifiedName() != null) {
            addSite(ReferenceSite.Kind.METADATA, hash.qualifiedName(), scope);
            return true;
        }
        return false;
    }

    /** Definitions (classifiers), whose ':>' names a definition; feature-like KerML rules excluded. */
    private static boolean isClassifierKind(String kind) {
        return kind != null && kind.endsWith("Definition")
            && !kind.equals("FeatureDefinition")
            && !kind.equals("ConnectorDefinition")
            && !kind.equals("BindingConnectorDefinition");
    }

    /** A reference site for the qualified name an expression starts with ('a::b' of 'a::b.c.d'). */
    private void leadingReference(ParserRuleContext e, String scope) {
        leadingReference(e, scope, ReferenceSite.Kind.REFERENCE);
    }

    private void leadingReference(ParserRuleContext e, String scope, ReferenceSite.Kind kind) {
        ParserRuleContext node = e;
        while (node != null) {
            if (node instanceof SysMLv2Parser.PrimaryExpressionContext pe && pe.getChildCount() > 1
                    && pe.getChild(0) instanceof SysMLv2Parser.BaseExpressionContext base
                    && soleQualifiedName(base) != null) {
                // 'a.b.c': the name a followed by '.b' and '.c' suffixes
                SysMLv2Parser.QualifiedNameContext q = soleQualifiedName(base);
                List<String> chain = new ArrayList<>();
                for (int i = 1; i < pe.getChildCount(); i++) {
                    ParseTree c = pe.getChild(i);
                    if (c instanceof SysMLv2Parser.SequenceSuffixContext sfx && sfx.getChildCount() == 2
                            && ".".equals(sfx.getChild(0).getText()) && sfx.getChild(1) instanceof SysMLv2Parser.NameContext n) {
                        chain.add(normalize(n.getText()));
                    } else {
                        break;
                    }
                }
                Token t = q.getStart();
                sites.add(new ReferenceSite(kind, segments(q), pe.getText(), scope, t.getLine(),
                    t.getCharPositionInLine(), chain));
                return;
            }
            if (node instanceof SysMLv2Parser.QualifiedNameContext q) {
                addSite(kind, q, scope);
                return;
            }
            if (node instanceof SysMLv2Parser.FeatureChainContext f) {
                List<String> segs = new ArrayList<>();
                segs.add(normalize(f.name(0).getText()));
                List<String> chain = new ArrayList<>();
                boolean dotted = false;
                for (int i = 1; i < f.getChildCount() - 1; i += 2) {
                    String op = f.getChild(i).getText();
                    if (!dotted && "::".equals(op)) {
                        segs.add(normalize(f.getChild(i + 1).getText()));
                    } else if (".".equals(op)) {
                        dotted = true;
                        chain.add(normalize(f.getChild(i + 1).getText()));
                    } else {
                        break;
                    }
                }
                Token t = f.getStart();
                sites.add(new ReferenceSite(kind, segs, f.getText(), scope, t.getLine(),
                    t.getCharPositionInLine(), chain));
                return;
            }
            ParserRuleContext first = null;
            for (int i = 0; i < node.getChildCount(); i++) {
                if (node.getChild(i) instanceof ParserRuleContext r) {
                    first = r;
                    break;
                } else if (node.getChild(i) instanceof TerminalNode) {
                    return;                   // starts with a token (literal, 'new', '(' ...): nothing to check
                }
            }
            if (first == null || first.getStart() != e.getStart()) {
                return;
            }
            node = first;
        }
    }

    /** 'via p': the port (or other feature) the signal is sent or accepted through, when it is a plain name. */
    private void viaSites(ParserRuleContext ctx, String scope) {
        for (int i = 0; i + 1 < ctx.getChildCount(); i++) {
            // 'via p' names the sending port, 'to a.b' the receiving feature (its leading name and the chain after it)
            if (ctx.getChild(i) instanceof TerminalNode t
                    && (t.getSymbol().getType() == SysMLv2Parser.VIA || t.getSymbol().getType() == SysMLv2Parser.TO)
                    && ctx.getChild(i + 1) instanceof SysMLv2Parser.ExpressionContext e) {
                SysMLv2Parser.QualifiedNameContext q = soleQualifiedName(e);
                if (q != null) {
                    addSite(ReferenceSite.Kind.REFERENCE, q, scope);
                } else {
                    leadingReference(e, scope);
                }
            }
        }
    }

    private void addSite(ReferenceSite.Kind kind, SysMLv2Parser.QualifiedNameContext q, String scope) {
        Token start = q.getStart();
        sites.add(new ReferenceSite(kind, segments(q), q.getText(), scope, start.getLine(), start.getCharPositionInLine()));
    }

    // ------------------------------------------------------------------------------------------

    static List<String> segments(SysMLv2Parser.QualifiedNameContext q) {
        List<String> segs = new ArrayList<>();
        for (SysMLv2Parser.NameContext n : q.name()) {
            segs.add(normalize(n.getText()));
        }
        return segs;
    }

    private static String lastName(SysMLv2Parser.QualifiedNameContext q) {
        if (q == null || q.name().isEmpty()) {
            return null;
        }
        return normalize(q.name(q.name().size() - 1).getText());
    }

    private static String shortName(SysMLv2Parser.ShortNameContext s) {
        return s == null || s.name() == null ? null : normalize(s.name().getText());
    }

    /** Strip the quotes of an unrestricted name: 'sim config' and sim config are the same name. */
    public static String normalize(String name) {
        if (name != null && name.length() >= 2 && name.startsWith("'") && name.endsWith("'")) {
            return name.substring(1, name.length() - 1).replace("\\'", "'").replace("\\\\", "\\");
        }
        return name;
    }
}
