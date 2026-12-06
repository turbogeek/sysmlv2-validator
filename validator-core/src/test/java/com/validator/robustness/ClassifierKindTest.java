package com.validator.robustness;

import com.validator.parser.SysMLv2ParserFacade;
import com.validator.parser.SysMLv2ParserFacade.SyntaxError;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.ValueSource;

import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * KerML 7.4.2 and 7.4.4: data types never share instances with classes or associations, and structures and
 * behaviors do not overlap. Each rejected case is one the OMG Pilot 0.63.0 reports with validateDataTypeSpecialization,
 * validateClassSpecialization, validateStructureSpecialization or validateBehaviorSpecialization; each accepted case
 * passes the Pilot.
 */
@DisplayName("KerML classifiers that specialize a kind they may not")
class ClassifierKindTest {

    private static final String LIB = "datatype D; class C; struct S; behavior B; function F { return r; }\n"
        + "assoc A { end feature a : S [1]; end feature b : S [1]; }\n";
    private static final String ENDS = " { end feature a : S [1]; end feature b : S [1]; }";

    private final SysMLv2ParserFacade parser = new SysMLv2ParserFacade();

    private List<SyntaxError> errors(String body) {
        return parser.parseString("package P {\n" + LIB + body + "\n}", "m.kerml").getSyntaxErrors();
    }

    @ParameterizedTest(name = "{0}")
    @CsvSource(delimiter = '|', value = {
        "datatype X :> C;           | Cannot specialize class or association",
        "datatype X :> A;           | Cannot specialize class or association",
        "datatype X :> B;           | Cannot specialize class or association",
        "class X :> D;              | Cannot specialize data type or association",
        "class X :> A;              | Cannot specialize data type or association",
        "struct X :> D;             | Cannot specialize data type or association",
        "behavior X :> D;           | Cannot specialize data type or association",
        "struct X :> B;             | Cannot specialize behavior",
        "metaclass X :> B;          | Cannot specialize behavior",
        "behavior X :> S;           | Cannot specialize structure",
        "function X :> S;           | Cannot specialize structure",
        "predicate X :> S;          | Cannot specialize structure",
        "struct X :> ScalarValues::Real; | Cannot specialize data type or association",
    })
    @DisplayName("Kinds that never share instances: one error on the general type")
    void rejected(String decl, String message) {
        List<SyntaxError> errors = errors(decl);
        assertEquals(1, errors.size(), decl + " -> " + errors);
        assertTrue(errors.get(0).getMessage().contains(message), errors.toString());
    }

    @Test
    @DisplayName("interaction and assoc struct: the structure and behavior rules still apply")
    void interactionAndAssocStruct() {
        List<SyntaxError> e1 = errors("interaction X :> S" + ENDS);
        assertEquals(1, e1.size(), e1.toString());
        assertTrue(e1.get(0).getMessage().contains("Cannot specialize structure"), e1.toString());
        List<SyntaxError> e2 = errors("assoc struct X :> B" + ENDS);
        assertEquals(1, e2.size(), e2.toString());
        assertTrue(e2.get(0).getMessage().contains("Cannot specialize behavior"), e2.toString());
    }

    @Test
    @DisplayName("The error sits on the general type's name")
    void position() {
        List<SyntaxError> errors = parser.parseString(
            "package P { struct Frog; datatype Odd :> Frog; }", "m.kerml").getSyntaxErrors();
        assertEquals(1, errors.size(), errors.toString());
        assertEquals(1, errors.get(0).getLine());
        assertEquals(41, errors.get(0).getCharPositionInLine());
    }

    @Test
    @DisplayName("An imported ScalarValues name is a data type")
    void importedScalar() {
        List<SyntaxError> errors = parser.parseString(
            "package P { private import ScalarValues::*; struct X :> Real; }", "m.kerml").getSyntaxErrors();
        assertEquals(1, errors.size(), errors.toString());
    }

    @ParameterizedTest
    @ValueSource(strings = {
        "datatype X :> D;",
        "class X :> C;",
        "class X :> S;",
        "struct X :> C;",
        "behavior X :> C;",
        "function X :> B;",
        "predicate X :> F;",
        "classifier X :> D, S;",
        "assoc X :> D { end feature a : S [1]; end feature b : S [1]; }",
        "assoc struct X :> A { end feature a : S [1]; end feature b : S [1]; }",
        "interaction X :> A, B { end feature a : S [1]; end feature b : S [1]; }",
        "datatype X :> ScalarValues::Real;",
        "struct X :> Elsewhere::Thing;",
    })
    @DisplayName("Accepted by the Pilot: no error")
    void accepted(String decl) {
        List<SyntaxError> errors = errors(decl);
        assertTrue(errors.isEmpty(), decl + " -> " + errors);
    }

    @Test
    @DisplayName("A name is resolved in its own namespace first")
    void innermostFirst() {
        List<SyntaxError> errors = parser.parseString(
            "package P { struct Frog; namespace N { datatype Frog; datatype R :> Frog; } }", "m.kerml").getSyntaxErrors();
        assertTrue(errors.isEmpty(), errors.toString());
    }

    @Test
    @DisplayName("SysML files are not checked")
    void sysmlNotChecked() {
        List<SyntaxError> errors = parser.parseString(
            "package P { attribute def D; part def X :> D; }", "m.sysml").getSyntaxErrors();
        assertTrue(errors.stream().noneMatch(e -> e.getMessage().contains("Cannot specialize")), errors.toString());
    }
}
