package com.validator.robustness;

import com.validator.parser.SysMLv2ParserFacade;
import com.validator.parser.SysMLv2ParserFacade.SyntaxError;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * KerML type and classifier declarations the combined grammar accepted but the OMG Pilot 0.63.0 rejects.
 * KerML 8.2.4.1.1: {@code TypeDeclaration = ... ( SpecializationPart | ConjugationPart )+ TypeRelationshipPart*};
 * 8.2.4.2.1: {@code ClassifierDeclaration = ... ( SuperclassingPart | ConjugationPart )? TypeRelationshipPart*}.
 */
@DisplayName("KerML type and classifier declarations")
class TypeDeclarationTest {

    private final SysMLv2ParserFacade parser = new SysMLv2ParserFacade();

    private List<SyntaxError> errors(String member) {
        String source = "package P {\n    classifier A;\n    classifier B;\n    " + member + "\n}\n";
        return parser.parseString(source, "p.kerml").getSyntaxErrors();
    }

    @ParameterizedTest
    @ValueSource(strings = {
        "type T;",
        "type T {}",
        "type T disjoint from B;",
        "type T unions A, B;",
        "type T typed by A;",
        "type T disjoint from B specializes A;",
        "type T specializes A conjugates B;",
        "type T ~ A ~ B;",
        "classifier C :> A :> B;",
        "classifier C :>> A;",
        "classifier C subsets A;",
        "classifier C ~ A specializes B;",
        "classifier C disjoint from B specializes A;",
        "struct S ~ A specializes B;",
        "behavior H : A;",
    })
    @DisplayName("Rejected by the Pilot and the spec grammar: one error")
    void rejected(String member) {
        List<SyntaxError> errors = errors(member);
        assertEquals(1, errors.size(), member + " -> " + errors);
        assertEquals(4, errors.get(0).getLine(), errors.toString());
    }

    @ParameterizedTest
    @ValueSource(strings = {
        "type T specializes Base::Anything;",
        "type T :> A { }",
        "type T ~ A;",
        "type T specializes A disjoint from B;",
        "type T :> A unions A, B;",
        "type all T :> A;",
        "classifier C;",
        "classifier C {}",
        "classifier C :> A, B;",
        "classifier C ~ A;",
        "classifier C unions A, B;",
        "classifier C :> A disjoint from B;",
        "struct S :> A;",
        "class K;",
    })
    @DisplayName("Accepted by the Pilot: no error")
    void accepted(String member) {
        List<SyntaxError> errors = errors(member);
        assertTrue(errors.isEmpty(), member + " -> " + errors);
    }

    @org.junit.jupiter.api.Test
    @DisplayName("A bare type is reported where the Pilot reports it, at the ';'")
    void bareTypePosition() {
        List<SyntaxError> errors = errors("type T;");
        assertEquals(10, errors.get(0).getCharPositionInLine(), errors.toString());
        assertTrue(errors.get(0).getMessage().contains("specializes"), errors.toString());
    }
}
