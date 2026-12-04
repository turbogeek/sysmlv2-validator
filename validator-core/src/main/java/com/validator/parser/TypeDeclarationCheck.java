package com.validator.parser;

import com.validator.parser.SysMLv2ParserFacade.SyntaxError;
import org.antlr.v4.runtime.ParserRuleContext;
import org.antlr.v4.runtime.Token;
import org.antlr.v4.runtime.tree.ParseTree;
import org.antlr.v4.runtime.tree.ParseTreeWalker;

import java.util.ArrayList;
import java.util.List;

/**
 * Finds KerML type and classifier declarations that the combined grammar accepts but KerML does not.
 *
 * <p>The grammar lets every KerML type and classifier keyword take any {@code typeRelationship} in any order.
 * KerML 8.2.4.1.1 and 8.2.4.2.1 are narrower:</p>
 * <pre>
 * TypeDeclaration       = ... ( SpecializationPart | ConjugationPart )+ TypeRelationshipPart*
 * ClassifierDeclaration = ... ( SuperclassingPart  | ConjugationPart )? TypeRelationshipPart*
 * TypeRelationshipPart  = DisjoiningPart | UnioningPart | IntersectingPart | DifferencingPart
 * </pre>
 * <p>So a {@code type} must specialize or conjugate something ({@code type X;} is not valid; the spec's own
 * examples write {@code type X specializes Base::Anything;}); a classifier has at most one specialization list
 * or one conjugation; both come before {@code disjoint}, {@code unions}, {@code intersects} and
 * {@code differences}; and typing, subsetting, redefinition and reference subsetting belong to features, not
 * types. A type also cannot both specialize and conjugate (KerML 7.3.2.4: "a conjugated type cannot be the
 * specific type in any specialization relationship"), nor conjugate twice ("A type can be the conjugated type of
 * at most one conjugation relationship"). Each case is a syntax error in the OMG Pilot Implementation 0.63.0.</p>
 *
 * <p>Not reported: {@code type T :> A :> B;} (two specialization parts). The spec grammar allows it, the Pilot
 * rejects it, and it means the same as {@code type T :> A, B;}.</p>
 */
final class TypeDeclarationCheck {

    private TypeDeclarationCheck() {
    }

    /** Where a relationship may appear in a type or classifier declaration. */
    private enum Kind { SPECIALIZES, CONJUGATES, PART, FEATURE_ONLY }

    /**
     * The KerML type and classifier declarations in a parse tree that break the KerML declaration grammar.
     *
     * @param tree a parse tree
     * @return one error per declaration, at the first offending token
     */
    static List<SyntaxError> check(ParseTree tree) {
        List<SyntaxError> errors = new ArrayList<>();
        ParseTreeWalker.DEFAULT.walk(new SysMLv2ParserBaseListener() {
            @Override
            public void enterTypeDefinition(SysMLv2Parser.TypeDefinitionContext ctx) {
                checkDeclaration(ctx, ctx.typeRelationships(), true, errors);
            }

            @Override
            public void enterEveryRule(ParserRuleContext ctx) {
                if (isClassifierDeclaration(ctx)) {
                    checkDeclaration(ctx, ctx.getRuleContext(SysMLv2Parser.TypeRelationshipsContext.class, 0),
                        false, errors);
                }
            }
        }, tree);
        return errors;
    }

    private static boolean isClassifierDeclaration(ParserRuleContext ctx) {
        return ctx instanceof SysMLv2Parser.ClassifierDefinitionContext
            || ctx instanceof SysMLv2Parser.DatatypeDefinitionContext
            || ctx instanceof SysMLv2Parser.ClassDefinitionContext
            || ctx instanceof SysMLv2Parser.StructDefinitionContext
            || ctx instanceof SysMLv2Parser.BehaviorDefinitionContext
            || ctx instanceof SysMLv2Parser.FunctionDefinitionContext
            || ctx instanceof SysMLv2Parser.PredicateDefinitionContext
            || ctx instanceof SysMLv2Parser.InteractionDefinitionContext
            || ctx instanceof SysMLv2Parser.MetaclassDefinitionContext;
    }

    private static void checkDeclaration(ParserRuleContext decl, SysMLv2Parser.TypeRelationshipsContext rels,
            boolean isType, List<SyntaxError> errors) {
        String keyword = decl.getStart().getText();
        boolean sawPart = false;
        int specializes = 0;
        int conjugates = 0;
        if (rels != null) {
            for (SysMLv2Parser.TypeRelationshipContext rel : rels.typeRelationship()) {
                Token at = rel.getStart();
                Kind kind = kindOf(rel);
                String problem = null;
                if (kind == Kind.FEATURE_ONLY) {
                    problem = "'" + at.getText() + "' is for features; a '" + keyword
                        + "' declaration uses 'specializes' (':>') or 'conjugates' ('~')";
                } else if (kind == Kind.PART) {
                    sawPart = true;
                } else if (sawPart) {
                    problem = "'" + at.getText() + "' must come before 'disjoint', 'unions', 'intersects' and "
                        + "'differences' in a '" + keyword + "' declaration";
                } else if (kind == Kind.SPECIALIZES) {
                    specializes++;
                    if (conjugates > 0) {
                        problem = "a conjugated type cannot also specialize: '" + keyword
                            + "' takes 'conjugates' ('~') or 'specializes' (':>'), not both";
                    } else if (!isType && specializes > 1) {
                        problem = "a '" + keyword + "' declaration has one 'specializes' list: write ':> A, B'";
                    }
                } else {
                    conjugates++;
                    if (conjugates > 1) {
                        problem = "a type can conjugate only one other type";
                    } else if (specializes > 0) {
                        problem = "a type that specializes cannot also be conjugated: '" + keyword
                            + "' takes 'specializes' (':>') or 'conjugates' ('~'), not both";
                    }
                }
                if (problem != null) {
                    errors.add(new SyntaxError(at.getLine(), at.getCharPositionInLine(), problem, at.getText()));
                    return;
                }
            }
        }
        if (isType && specializes == 0 && conjugates == 0) {
            Token at = afterDeclaration(decl, rels);
            errors.add(new SyntaxError(at.getLine(), at.getCharPositionInLine(),
                "a 'type' declaration needs 'specializes' (':>') or 'conjugates' ('~'), "
                    + "for example 'type X specializes Base::Anything;'", at.getText()));
        }
    }

    /** The token where a missing specialization would have been: the first relationship, the body or the ';'. */
    private static Token afterDeclaration(ParserRuleContext decl, SysMLv2Parser.TypeRelationshipsContext rels) {
        if (rels != null) {
            return rels.getStart();
        }
        if (decl instanceof SysMLv2Parser.TypeDefinitionContext type) {
            if (type.definitionBody() != null) {
                return type.definitionBody().getStart();
            }
            if (type.SEMICOLON() != null) {
                return type.SEMICOLON().getSymbol();
            }
        }
        return decl.getStop();
    }

    private static Kind kindOf(SysMLv2Parser.TypeRelationshipContext rel) {
        if (rel.specializesClause() != null) {
            return Kind.SPECIALIZES;
        }
        if (rel.conjugatesClause() != null) {
            return Kind.CONJUGATES;
        }
        if (rel.unionsClause() != null || rel.intersectsClause() != null || rel.differencesClause() != null
                || rel.disjointClause() != null) {
            return Kind.PART;
        }
        return Kind.FEATURE_ONLY;
    }
}
