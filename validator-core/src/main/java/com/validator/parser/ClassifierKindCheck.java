package com.validator.parser;

import com.validator.parser.SysMLv2ParserFacade.SyntaxError;
import org.antlr.v4.runtime.ParserRuleContext;
import org.antlr.v4.runtime.tree.ParseTree;
import org.antlr.v4.runtime.tree.ParseTreeWalker;

import java.util.ArrayList;
import java.util.EnumSet;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * Reports a KerML classifier that specializes a classifier of a kind it may not specialize.
 *
 * <p>KerML 7.4.1-7.4.10 sorts classifiers into kinds, and some kinds never share instances: "data types cannot
 * also be classes or associations, or share instances with them" (7.4.2) and "Structures and behaviors do not
 * overlap" (7.4.4). The OMG Pilot Implementation 0.63.0 enforces this with four validation rules, and this check
 * reports the same cases with the same wording:</p>
 * <ul>
 *   <li>validateDataTypeSpecialization: a data type cannot specialize a class or an association;</li>
 *   <li>validateClassSpecialization: a class cannot specialize a data type, nor an association unless it is
 *       itself an association (an association structure or an interaction);</li>
 *   <li>validateStructureSpecialization: a structure cannot specialize a behavior;</li>
 *   <li>validateBehaviorSpecialization: a behavior cannot specialize a structure.</li>
 * </ul>
 *
 * <p>A general type is resolved only when it is declared in the same file (innermost namespace first, then
 * outward), or is a data type of the {@code ScalarValues} library named as {@code ScalarValues::X} or imported
 * with {@code import ScalarValues::*}. Anything else is left alone. A plain {@code classifier} or {@code type} has
 * no kind, so it may specialize anything and be specialized by anything.</p>
 */
final class ClassifierKindCheck {

    private ClassifierKindCheck() {
    }

    /** What a classifier keyword makes a classifier. */
    private enum Trait { DATATYPE, CLASS, STRUCTURE, ASSOCIATION, BEHAVIOR }

    private static final Set<String> SCALAR_VALUES = Set.of("ScalarValue", "Boolean", "String", "NumericalValue",
        "Number", "Complex", "Real", "Rational", "Integer", "Natural", "Positive");

    /**
     * The specializations in a parse tree that join classifier kinds KerML keeps apart.
     *
     * @param tree a parse tree
     * @return one error per offending general type, at its name
     */
    static List<SyntaxError> check(ParseTree tree) {
        Map<String, Set<Trait>> declared = new HashMap<>();
        boolean[] importsScalarValues = {false};
        List<ParserRuleContext> classifiers = new ArrayList<>();
        ParseTreeWalker.DEFAULT.walk(new SysMLv2ParserBaseListener() {
            @Override
            public void enterEveryRule(ParserRuleContext ctx) {
                if (ctx instanceof SysMLv2Parser.ImportDeclarationContext imp
                    && imp.qualifiedNameWithWildcard().getText().startsWith("ScalarValues::")) {
                    importsScalarValues[0] = true;
                }
                Set<Trait> traits = traitsOf(ctx);
                if (traits == null) {
                    return;
                }
                classifiers.add(ctx);
                String name = nameOf(ctx);
                List<String> scope = scopeOf(ctx);
                if (name != null && scope != null) {
                    declared.put(join(scope, name), traits);
                }
            }
        }, tree);

        List<SyntaxError> errors = new ArrayList<>();
        for (ParserRuleContext ctx : classifiers) {
            Set<Trait> specific = traitsOf(ctx);
            SysMLv2Parser.TypeRelationshipsContext rels =
                ctx.getRuleContext(SysMLv2Parser.TypeRelationshipsContext.class, 0);
            if (rels == null || specific.isEmpty()) {
                continue;
            }
            List<String> scope = scopeOf(ctx);
            for (SysMLv2Parser.TypeRelationshipContext rel : rels.typeRelationship()) {
                if (rel.specializesClause() == null) {
                    continue;
                }
                for (int i = 0; i < rel.specializesClause().getChildCount(); i++) {
                    ParseTree child = rel.specializesClause().getChild(i);
                    if (!(child instanceof SysMLv2Parser.QualifiedNameContext
                        || child instanceof SysMLv2Parser.FeatureChainContext)
                        || child.getText().contains(".")) {
                        continue;
                    }
                    ParserRuleContext target = (ParserRuleContext) child;
                    Set<Trait> general = resolve(target.getText(), scope, declared, importsScalarValues[0]);
                    String problem = general == null ? null : problem(specific, general);
                    if (problem != null) {
                        errors.add(new SyntaxError(target.getStart().getLine(),
                            target.getStart().getCharPositionInLine(),
                            "'" + target.getText() + "': " + problem, target.getText()));
                    }
                }
            }
        }
        return errors;
    }

    /** The Pilot's message for a forbidden specialization, or null when it is allowed. */
    private static String problem(Set<Trait> specific, Set<Trait> general) {
        if (specific.contains(Trait.DATATYPE)
            && (general.contains(Trait.CLASS) || general.contains(Trait.ASSOCIATION))) {
            return "Cannot specialize class or association (a data type classifies values, which are never "
                + "occurrences or links)";
        }
        if (specific.contains(Trait.CLASS) && (general.contains(Trait.DATATYPE)
            || general.contains(Trait.ASSOCIATION) && !specific.contains(Trait.ASSOCIATION))) {
            return "Cannot specialize data type or association";
        }
        if (specific.contains(Trait.STRUCTURE) && general.contains(Trait.BEHAVIOR)) {
            return "Cannot specialize behavior (structures and behaviors do not overlap)";
        }
        if (specific.contains(Trait.BEHAVIOR) && general.contains(Trait.STRUCTURE)) {
            return "Cannot specialize structure (structures and behaviors do not overlap)";
        }
        return null;
    }

    /** The traits a classifier declaration gives, empty for classifier and type, null for anything else. */
    private static Set<Trait> traitsOf(ParserRuleContext ctx) {
        if (ctx instanceof SysMLv2Parser.ClassifierDefinitionContext || ctx instanceof SysMLv2Parser.TypeDefinitionContext) {
            return EnumSet.noneOf(Trait.class);
        }
        if (ctx instanceof SysMLv2Parser.DatatypeDefinitionContext) {
            return EnumSet.of(Trait.DATATYPE);
        }
        if (ctx instanceof SysMLv2Parser.ClassDefinitionContext) {
            return EnumSet.of(Trait.CLASS);
        }
        if (ctx instanceof SysMLv2Parser.StructDefinitionContext || ctx instanceof SysMLv2Parser.MetaclassDefinitionContext) {
            return EnumSet.of(Trait.CLASS, Trait.STRUCTURE);
        }
        if (ctx instanceof SysMLv2Parser.AssocDefinitionContext assoc) {
            return assoc.ASSOC_STRUCT() != null ? EnumSet.of(Trait.CLASS, Trait.STRUCTURE, Trait.ASSOCIATION)
                : EnumSet.of(Trait.ASSOCIATION);
        }
        if (ctx instanceof SysMLv2Parser.BehaviorDefinitionContext || ctx instanceof SysMLv2Parser.FunctionDefinitionContext
            || ctx instanceof SysMLv2Parser.PredicateDefinitionContext) {
            return EnumSet.of(Trait.CLASS, Trait.BEHAVIOR);
        }
        if (ctx instanceof SysMLv2Parser.InteractionDefinitionContext) {
            return EnumSet.of(Trait.CLASS, Trait.BEHAVIOR, Trait.ASSOCIATION);
        }
        return null;
    }

    private static Set<Trait> resolve(String name, List<String> scope, Map<String, Set<Trait>> declared,
                                      boolean importsScalarValues) {
        String n = name.startsWith("$::") ? name.substring(3) : name;
        if (scope != null) {
            for (int i = scope.size(); i >= 0; i--) {
                String candidate = i == 0 ? n : String.join("::", scope.subList(0, i)) + "::" + n;
                if (declared.containsKey(candidate)) {
                    return declared.get(candidate);
                }
            }
        }
        if (n.startsWith("ScalarValues::") && SCALAR_VALUES.contains(n.substring("ScalarValues::".length()))
            || importsScalarValues && !n.contains("::") && SCALAR_VALUES.contains(n)) {
            return EnumSet.of(Trait.DATATYPE);
        }
        return null;
    }

    /** The names of the namespaces and types around a declaration, outermost first; null if one is unnamed. */
    private static List<String> scopeOf(ParserRuleContext ctx) {
        List<String> names = new ArrayList<>();
        for (ParserRuleContext p = ctx.getParent(); p != null; p = p.getParent()) {
            if (p instanceof SysMLv2Parser.PackageDeclarationContext pkg) {
                if (pkg.qualifiedName() == null) {
                    return null;
                }
                prepend(names, pkg.qualifiedName().getText());
            } else if (p instanceof SysMLv2Parser.LibraryPackageDeclarationContext lib) {
                if (lib.qualifiedName() == null) {
                    return null;
                }
                prepend(names, lib.qualifiedName().getText());
            } else if (p instanceof SysMLv2Parser.NamespaceDeclarationContext ns) {
                if (ns.qualifiedName() == null) {
                    return null;
                }
                prepend(names, ns.qualifiedName().getText());
            } else if (traitsOf(p) != null) {
                String n = nameOf(p);
                if (n == null) {
                    return null;
                }
                names.add(0, n);
            }
        }
        return names;
    }

    private static void prepend(List<String> names, String qualified) {
        String[] parts = qualified.split("::");
        for (int i = parts.length - 1; i >= 0; i--) {
            names.add(0, unquote(parts[i]));
        }
    }

    private static String nameOf(ParserRuleContext ctx) {
        SysMLv2Parser.DeclarationNameContext d = ctx.getRuleContext(SysMLv2Parser.DeclarationNameContext.class, 0);
        return d != null && d.name() != null ? unquote(d.name().getText()) : null;
    }

    private static String unquote(String name) {
        return name.length() > 1 && name.startsWith("'") && name.endsWith("'")
            ? name.substring(1, name.length() - 1) : name;
    }

    private static String join(List<String> scope, String name) {
        return scope.isEmpty() ? name : String.join("::", scope) + "::" + name;
    }
}
