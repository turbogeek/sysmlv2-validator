package com.validator.parser;

import com.validator.parser.SysMLv2ParserFacade.SyntaxError;
import org.antlr.v4.runtime.ParserRuleContext;
import org.antlr.v4.runtime.Token;
import org.antlr.v4.runtime.tree.ParseTree;
import org.antlr.v4.runtime.tree.ParseTreeWalker;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Finds KerML metadata features the OMG Pilot rejects (KerML 7.4.13, pp. 68-70).
 *
 * <p>"A metadata feature is syntactically a feature (see 7.3.4 ) that is typed by a single metaclass". "Any owned
 * feature of a metadata feature must be a redefinition of a feature of the typing metaclass". And a metaclass whose
 * features subset {@code Metaobject::annotatedElement} limits what its metadata may annotate. The Pilot 0.63.0
 * reports:</p>
 * <pre>
 * struct Costume;           struct Heron { @Costume; }               // Must have a concrete type
 * metaclass Costume { feature theme : String; }
 * struct Heron { @Costume { colour = "green"; } }                    // Must redefine an owning-type feature
 * metaclass DanceStep { subsets annotatedElement : KerML::Behavior; }
 * struct Options { @DanceStep; }                                     // Cannot annotate Structure
 * </pre>
 *
 * <p>The check only looks at metaclasses and types declared in the same file under a simple name that is declared
 * once, so it never reports a model the Pilot accepts. A metaclass with a supertype written out may inherit features,
 * so its body is not checked.</p>
 */
final class MetadataCheck {

    private record Metaclass(Set<String> features, Set<String> annotates, boolean specializes) {
    }

    private static final Pattern ANNOTATED = Pattern.compile("subsetsannotatedElement:(?:KerML::)?([A-Za-z]+);?");

    private MetadataCheck() {
    }

    static List<SyntaxError> check(ParseTree tree) {
        List<SyntaxError> errors = new ArrayList<>();
        Map<String, Integer> counts = new HashMap<>();
        Map<String, ParserRuleContext> decls = new HashMap<>();
        Map<String, Metaclass> metaclasses = new HashMap<>();
        List<ParserRuleContext> uses = new ArrayList<>();

        ParseTreeWalker.DEFAULT.walk(new SysMLv2ParserBaseListener() {
            @Override
            public void enterEveryRule(ParserRuleContext ctx) {
                if (ctx instanceof SysMLv2Parser.PrefixesContext pre) {
                    hashBeforePrefix(pre, errors);
                }
                if (ctx instanceof SysMLv2Parser.MetadataAnnotationContext || ctx instanceof SysMLv2Parser.MetadataUsageContext
                    || ctx instanceof SysMLv2Parser.HashAnnotationContext) {
                    uses.add(ctx);
                    return;
                }
                for (String n : new LinkedHashSet<>(NamespaceAccessCheck.declaredNames(ctx))) {
                    counts.merge(n, 1, Integer::sum);
                    decls.put(n, ctx);
                }
                if (ctx instanceof SysMLv2Parser.MetaclassDefinitionContext m) {
                    Metaclass mc = metaclass(m);
                    for (String n : NamespaceAccessCheck.declaredNames(m)) {
                        metaclasses.put(n, mc);   // its name and its short name
                    }
                }
            }
        }, tree);

        for (ParserRuleContext use : uses) {
            SysMLv2Parser.QualifiedNameContext typeName = typeName(use);
            if (typeName == null || typeName.DOUBLE_COLON().size() > 0) {
                continue;
            }
            String type = unquote(typeName.getText());
            if (counts.getOrDefault(type, 0) != 1) {
                continue;
            }
            ParserRuleContext decl = decls.get(type);
            Token at = typeName.getStart();
            if (!(decl instanceof SysMLv2Parser.MetaclassDefinitionContext)) {
                if (NamespaceAccessCheck.metaclasses(decl) != null) {
                    errors.add(new SyntaxError(at.getLine(), at.getCharPositionInLine(),
                        "Must have a concrete type: '" + type + "' is not a metaclass, and a metadata feature is typed by "
                            + "a metaclass (KerML 7.4.13, validateMetadataFeatureMetadataNotAbstract)", at.getText()));
                }
                continue;
            }
            Metaclass mc = metaclasses.get(type);
            if (mc == null) {
                continue;
            }
            SysMLv2Parser.MetadataBodyContext body = body(use);
            if (body != null && !mc.specializes()) {
                for (SysMLv2Parser.MetadataBodyElementContext e : body.metadataBodyElement()) {
                    if (e.usageName() != null && !mc.features().contains(unquote(e.usageName().getText()))) {
                        Token t = e.usageName().getStart();
                        errors.add(new SyntaxError(t.getLine(), t.getCharPositionInLine(),
                            "Must redefine an owning-type feature: '" + type + "' has no feature '" + e.usageName().getText()
                                + "' (KerML 7.4.13, invalidateMetadataFeatureBody)", t.getText()));
                    }
                }
            }
            if (!mc.annotates().isEmpty()) {
                for (ParserRuleContext target : annotated(use, counts, decls)) {
                    Set<String> kinds = NamespaceAccessCheck.metaclasses(target);
                    if (kinds == null || kinds.contains("?")) {
                        continue;
                    }
                    boolean ok = mc.annotates().stream().anyMatch(kinds::contains);
                    if (!ok) {
                        errors.add(new SyntaxError(at.getLine(), at.getCharPositionInLine(),
                            "Cannot annotate " + kindName(target) + ": metadata '" + type + "' may only annotate "
                                + String.join(" or ", mc.annotates()) + " (KerML 7.4.13, validateMetadataFeatureAnnotatedElement)",
                            at.getText()));
                    }
                }
            }
        }
        return errors;
    }

    private static Metaclass metaclass(SysMLv2Parser.MetaclassDefinitionContext m) {
        Set<String> features = new LinkedHashSet<>();
        Set<String> annotates = new LinkedHashSet<>();
        SysMLv2Parser.DefinitionBodyContext body = m.definitionBody();
        if (body != null) {
            for (SysMLv2Parser.DefinitionBodyElementContext e : body.definitionBodyElement()) {
                Matcher a = ANNOTATED.matcher(e.getText());
                if (a.lookingAt()) {
                    annotates.add(a.group(1));
                    continue;
                }
                collectNames(e, features);
            }
        }
        return new Metaclass(features, annotates, m.typeRelationships() != null);
    }

    /** The names declared by a body element (one level: the feature declaration it holds). */
    private static void collectNames(ParserRuleContext e, Set<String> out) {
        for (int i = 0; i < e.getChildCount(); i++) {
            ParseTree c = e.getChild(i);
            if (c instanceof ParserRuleContext p) {
                List<String> names = NamespaceAccessCheck.declaredNames(p);
                if (!names.isEmpty()) {
                    names.forEach(n -> out.add(unquote(n)));
                } else if (!(p instanceof SysMLv2Parser.DefinitionBodyContext) && !(p instanceof SysMLv2Parser.UsageBodyContext)) {
                    collectNames(p, out);
                }
            }
        }
    }

    private static SysMLv2Parser.QualifiedNameContext typeName(ParserRuleContext use) {
        if (use instanceof SysMLv2Parser.MetadataAnnotationContext a) {
            return a.qualifiedName(0);
        }
        if (use instanceof SysMLv2Parser.MetadataUsageContext u) {
            return u.qualifiedName(0);
        }
        return ((SysMLv2Parser.HashAnnotationContext) use).qualifiedName();
    }

    private static SysMLv2Parser.MetadataBodyContext body(ParserRuleContext use) {
        if (use instanceof SysMLv2Parser.MetadataAnnotationContext a) {
            return a.metadataBody();
        }
        if (use instanceof SysMLv2Parser.MetadataUsageContext u) {
            return u.metadataBody();
        }
        return null;
    }

    /** The declarations a metadata feature annotates: its about targets, or else the declaration that holds it. */
    private static List<ParserRuleContext> annotated(ParserRuleContext use, Map<String, Integer> counts, Map<String, ParserRuleContext> decls) {
        List<ParserRuleContext> out = new ArrayList<>();
        List<SysMLv2Parser.QualifiedNameContext> names = use instanceof SysMLv2Parser.MetadataAnnotationContext a ? a.qualifiedName()
            : use instanceof SysMLv2Parser.MetadataUsageContext u ? u.qualifiedName() : List.of();
        if (names.size() > 1) {
            for (SysMLv2Parser.QualifiedNameContext q : names.subList(1, names.size())) {
                String n = unquote(q.getText());
                if (q.DOUBLE_COLON().isEmpty() && counts.getOrDefault(n, 0) == 1) {
                    out.add(decls.get(n));
                }
            }
            return out;
        }
        if (use instanceof SysMLv2Parser.HashAnnotationContext) {
            // '#tag struct S;': the declaration whose prefixes hold the annotation
            for (ParserRuleContext p = use.getParent(); p != null; p = p.getParent()) {
                if (!NamespaceAccessCheck.declaredNames(p).isEmpty()) {
                    out.add(p);
                    return out;
                }
                for (int i = 0; i < p.getChildCount(); i++) {
                    if (p.getChild(i) instanceof ParserRuleContext c && !NamespaceAccessCheck.declaredNames(c).isEmpty()) {
                        out.add(c);   // the prefixes sit beside the declaration they annotate
                        return out;
                    }
                }
                if (p instanceof SysMLv2Parser.DefinitionBodyContext || p instanceof SysMLv2Parser.UsageBodyContext
                    || p instanceof SysMLv2Parser.PackageBodyContext) {
                    return out;
                }
            }
            return out;
        }
        for (ParserRuleContext p = use.getParent(); p != null; p = p.getParent()) {
            if (p instanceof SysMLv2Parser.DefinitionBodyContext || p instanceof SysMLv2Parser.UsageBodyContext
                || p instanceof SysMLv2Parser.PackageBodyContext) {
                out.add(p.getParent());
                return out;
            }
            if (p instanceof SysMLv2Parser.RootNamespaceContext) {
                return out;
            }
        }
        return out;
    }

    private static String kindName(ParserRuleContext ctx) {
        String n = ctx.getClass().getSimpleName().replace("Context", "");
        return switch (n) {
            case "StructDefinition" -> "Structure";
            case "ClassDefinition" -> "Class";
            case "DatatypeDefinition" -> "DataType";
            case "BehaviorDefinition" -> "Behavior";
            case "FunctionDefinition" -> "Function";
            case "PredicateDefinition" -> "Predicate";
            case "AssocDefinition" -> "Association";
            case "PackageDeclaration" -> "Package";
            case "StepUsage" -> "Step";
            default -> n.contains("Feature") ? "Feature" : n.replace("Definition", "");
        };
    }

    private static String unquote(String name) {
        return name.length() > 1 && name.startsWith("'") && name.endsWith("'") ? name.substring(1, name.length() - 1) : name;
    }

    /**
     * KerML 7.4.13 (p. 70): "The user-defined keyword is placed immediately before the language-defined (reserved)
     * keyword for the declaration". So {@code composite #part feature lamp;} is right and {@code #part composite
     * feature lamp;} is not; the OMG Pilot 0.63.0 reports "no viable alternative at input 'composite'".
     */
    private static void hashBeforePrefix(SysMLv2Parser.PrefixesContext pre, List<SyntaxError> errors) {
        String hash = null;
        for (int i = 0; i < pre.getChildCount(); i++) {
            if (pre.getChild(i) instanceof SysMLv2Parser.HashAnnotationContext h) {
                hash = h.getText();
            } else if (hash != null && pre.getChild(i) instanceof SysMLv2Parser.FeaturePrefixContext fp) {
                Token at = fp.getStart();
                errors.add(new SyntaxError(at.getLine(), at.getCharPositionInLine(),
                    "'" + at.getText() + "' must come before " + hash + ": a user-defined keyword goes right before the "
                        + "reserved keyword, as in " + at.getText() + " " + hash + " feature (KerML 7.4.13)", at.getText()));
                return;
            }
        }
    }
}
