package com.validator.parser;

import com.validator.parser.SysMLv2ParserFacade.SyntaxError;
import org.antlr.v4.runtime.ParserRuleContext;
import org.antlr.v4.runtime.Token;
import org.antlr.v4.runtime.TokenStream;
import org.antlr.v4.runtime.tree.ParseTree;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.Deque;
import java.util.List;
import java.util.Set;

/**
 * Finds SysML declarations that the combined SysML and KerML grammar accepts but SysML does not. Each is an error
 * in the OMG Pilot Implementation 0.63.0:
 *
 * <ul>
 *   <li>{@code part def Tapeworm : Parasite;}: a definition has only a SubclassificationPart (SysML 8.2.2.6.1), so
 *       it specializes with {@code :>}. The grammar gives definitions and usages the same relationships.</li>
 *   <li>{@code part tapeworm :: Tapeworm;}: {@code ::} only separates the names of a qualified name. The grammar
 *       makes a usage's name and its ';' optional, so it read a part without a name and then the expression
 *       {@code tapeworm::Tapeworm}.</li>
 *   <li>{@code attribute full : Boolean = level = capacity;}: a usage has one ValuePart (SysML 8.2.2.6.2), and
 *       {@code =} is not an operator. The grammar takes values among the relationships, which repeat.</li>
 *   <li>{@code ref item s ::> lab.a ::> lab.b;}: "A Feature must have at most one ownedSubsetting that is an
 *       ReferenceSubsetting" (KerML 8.3.3.3.4, validateFeatureOwnedReferenceSubsetting).</li>
 * </ul>
 *
 * <p>The check runs on trees without syntax errors only, so that a line the parser already rejects is not
 * reported twice.</p>
 */
final class SysmlDeclarationCheck {

    /**
     * Usage keywords that a declaration follows. After these a name and '::' is never valid, unlike after
     * 'satisfy', 'perform' or 'flow', which may name an existing element.
     */
    private static final Set<Integer> DECLARING_KEYWORDS = Set.of(
        SysMLv2Lexer.PART, SysMLv2Lexer.ATTRIBUTE, SysMLv2Lexer.ITEM, SysMLv2Lexer.PORT, SysMLv2Lexer.ACTION,
        SysMLv2Lexer.STATE, SysMLv2Lexer.REQUIREMENT, SysMLv2Lexer.CONSTRAINT, SysMLv2Lexer.CALC,
        SysMLv2Lexer.OCCURRENCE, SysMLv2Lexer.VIEW, SysMLv2Lexer.VIEWPOINT, SysMLv2Lexer.RENDERING,
        SysMLv2Lexer.CONCERN, SysMLv2Lexer.CASE, SysMLv2Lexer.ANALYSIS, SysMLv2Lexer.VERIFICATION,
        SysMLv2Lexer.USE_CASE);

    private SysmlDeclarationCheck() {
    }

    /**
     * The declarations of a SysML file that break the rules above.
     *
     * @param tree   a parse tree of a .sysml file
     * @param tokens the tree's tokens
     * @return the errors, in source order
     */
    static List<SyntaxError> check(ParseTree tree, TokenStream tokens) {
        List<SyntaxError> errors = new ArrayList<>();
        // Iterative, not recursive: a tree as deep as the parser could build must not overflow here
        Deque<ParseTree> pending = new ArrayDeque<>();
        pending.push(tree);
        while (!pending.isEmpty()) {
            if (!(pending.pop() instanceof ParserRuleContext ctx)) {
                continue;
            }
            SysMLv2Parser.TypeRelationshipsContext definition =
                ctx.getRuleContext(SysMLv2Parser.TypeRelationshipsContext.class, 0);
            if (definition != null) {
                checkDefinition(definition, errors);
            }
            checkValues(ctx, errors);
            if (ctx instanceof SysMLv2Parser.FeatureRelationshipsContext relationships) {
                checkReferences(relationships, errors);
            }
            for (int i = ctx.getChildCount() - 1; i >= 0; i--) {
                pending.push(ctx.getChild(i));
            }
        }
        checkDoubleColons(tokens, errors);
        errors.sort(Comparator.comparingInt(SyntaxError::getLine)
            .thenComparingInt(SyntaxError::getCharPositionInLine));
        return errors;
    }

    private static void checkDefinition(SysMLv2Parser.TypeRelationshipsContext rels, List<SyntaxError> errors) {
        for (SysMLv2Parser.TypeRelationshipContext rel : rels.typeRelationship()) {
            if (rel.typingClause() != null || rel.redefinesClause() != null || rel.subsetsClause() != null
                    || rel.referencesClause() != null) {
                Token at = rel.getStart();
                errors.add(error(at, "'" + at.getText() + "' is for usages; a definition specializes with ':>'"));
                return;
            }
        }
    }

    /** A declaration's values are its own valueInit children and those among its feature relationships. */
    private static void checkValues(ParserRuleContext decl, List<SyntaxError> errors) {
        List<SysMLv2Parser.ValueInitContext> values = new ArrayList<>();
        SysMLv2Parser.FeatureRelationshipsContext rels =
            decl.getRuleContext(SysMLv2Parser.FeatureRelationshipsContext.class, 0);
        if (rels != null) {
            for (SysMLv2Parser.FeatureRelationshipContext rel : rels.featureRelationship()) {
                if (rel.valueInit() != null) {
                    values.add(rel.valueInit());
                }
            }
        }
        if (!(decl instanceof SysMLv2Parser.FeatureRelationshipContext)) {
            values.addAll(decl.getRuleContexts(SysMLv2Parser.ValueInitContext.class));
        }
        if (values.size() > 1) {
            Token at = values.get(1).getStart();
            String hint = at.getType() == SysMLv2Lexer.EQUALS ? "; to compare, write '=='" : "";
            errors.add(error(at, "unexpected '" + at.getText() + "': the usage already has a value" + hint));
        }
    }

    private static void checkReferences(SysMLv2Parser.FeatureRelationshipsContext rels, List<SyntaxError> errors) {
        int count = 0;
        for (SysMLv2Parser.FeatureRelationshipContext rel : rels.featureRelationship()) {
            SysMLv2Parser.ReferencesClauseContext clause =
                rel.typeRelationship() == null ? null : rel.typeRelationship().referencesClause();
            if (clause == null) {
                continue;
            }
            count++;
            Token at = count > 1 ? clause.getStart()
                : clause.COMMA().isEmpty() ? null : clause.COMMA(0).getSymbol();
            if (at != null) {
                errors.add(error(at, "a usage references at most one feature with '::>'"
                    + " (KerML validateFeatureOwnedReferenceSubsetting)"));
                return;
            }
        }
    }

    private static void checkDoubleColons(TokenStream tokens, List<SyntaxError> errors) {
        for (int i = 0; i < tokens.size(); i++) {
            Token keyword = tokens.get(i);
            if (keyword.getChannel() != Token.DEFAULT_CHANNEL || !DECLARING_KEYWORDS.contains(keyword.getType())) {
                continue;
            }
            Token name = SysMLv2ParserFacade.nextOnChannel(tokens, i);
            if (name == null || name.getType() != SysMLv2Lexer.ID && name.getType() != SysMLv2Lexer.QUOTED_ID) {
                continue;
            }
            Token colons = SysMLv2ParserFacade.nextOnChannel(tokens, name.getTokenIndex());
            if (colons == null || colons.getType() != SysMLv2Lexer.DOUBLE_COLON) {
                continue;
            }
            Token type = SysMLv2ParserFacade.nextOnChannel(tokens, colons.getTokenIndex());
            String fix = type == null || type.getType() != SysMLv2Lexer.ID && type.getType() != SysMLv2Lexer.QUOTED_ID
                ? "" : "; to type the usage, write '" + keyword.getText() + " "
                    + SysMLv2ParserFacade.abbreviate(name.getText()) + " : "
                    + SysMLv2ParserFacade.abbreviate(type.getText()) + "'";
            errors.add(error(colons, "unexpected '::': it separates the names of a qualified name, and '"
                + keyword.getText() + "' declares a new name" + fix));
        }
    }

    private static SyntaxError error(Token at, String message) {
        return new SyntaxError(at.getLine(), at.getCharPositionInLine(), message, at.toString());
    }
}
