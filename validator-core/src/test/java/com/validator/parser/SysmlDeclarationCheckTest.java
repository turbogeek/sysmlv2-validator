package com.validator.parser;

import com.validator.parser.SysMLv2ParserFacade.SyntaxError;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * SysML declarations that the combined grammar accepts and SysML does not. The OMG Pilot Implementation 0.63.0
 * rejects every line reported here and accepts every line that is not.
 */
@DisplayName("SysML declaration check")
class SysmlDeclarationCheckTest {

    private static final SysMLv2ParserFacade PARSER = new SysMLv2ParserFacade();

    @ParameterizedTest
    @ValueSource(strings = {"part def T : P;", "part def T defined by P;", "item def T : P { }",
        "attribute def T : P;", "action def T : P { }", "requirement def T : P;", "enum def T : P;",
        "part def T :>> P;", "part def T subsets P;", "part def T ::> P;"})
    @DisplayName("A definition can only specialize")
    void definitionOnlySpecializes(String line) {
        SyntaxError error = only(line);
        assertTrue(error.getMessage().contains("specializes with ':>'"), error.getMessage());
    }

    @ParameterizedTest
    @ValueSource(strings = {"part x :: T;", "action x :: T;", "item 'an x' :: T;", "state x :: T;",
        "requirement x :: T;", "port x :: T { }"})
    @DisplayName("'::' does not type a usage")
    void doubleColonIsNotTyping(String line) {
        SyntaxError error = only(line);
        assertTrue(error.getMessage().contains("'::'"), error.getMessage());
    }

    @Test
    @DisplayName("The '::' error is at the '::' and says to write ':'")
    void doubleColonPosition() {
        SyntaxError error = only("part x :: T;");
        assertEquals(2, error.getLine());
        assertEquals(7, error.getCharPositionInLine());
        assertTrue(error.getMessage().contains("write 'part x : T'"), error.getMessage());
    }

    @ParameterizedTest
    @ValueSource(strings = {"attribute full : B = level = capacity;", "attribute full = level = capacity;",
        "ref full : B = level = capacity;", "attribute n : N := 1 := 2;", "attribute n default 1 = 2;"})
    @DisplayName("A usage has one value")
    void oneValue(String line) {
        SyntaxError error = only(line);
        assertTrue(error.getMessage().contains("already has a value"), error.getMessage());
    }

    @Test
    @DisplayName("A second '=' suggests '=='")
    void secondEqualsSuggestsComparison() {
        assertTrue(only("attribute full : B = level = capacity;").getMessage().contains("'=='"));
    }

    @ParameterizedTest
    @ValueSource(strings = {"ref item s ::> lab.a ::> lab.b;", "ref item s references lab.a references lab.b;",
        "ref item s ::> lab.a, lab.b;"})
    @DisplayName("A usage has at most one reference subsetting")
    void oneReferenceSubsetting(String line) {
        SyntaxError error = only(line);
        assertTrue(error.getMessage().contains("at most one"), error.getMessage());
    }

    @ParameterizedTest
    @ValueSource(strings = {"part def T :> P;", "part def T specializes P, Q;", "part x : T :> y;",
        "part x defined by T subsets y;", "attribute :>> strength = 41;", "attribute redefines strength = 41;",
        "ref item s ::> lab.a;", "ref item s references lab.a;", "attribute full : B = level == capacity;",
        "attribute toiletPaper : Natural := 12;", "attribute n : N default 1;", "attribute n : N default = 1;",
        "part x : P::T;", "part x :> P::y;", "ref part x ::> P::y;",
        "connection c connect a ::> x to b ::> y;", "satisfy P::r by x;", "perform P::act;"})
    @DisplayName("Legal declarations are not reported")
    void legal(String line) {
        assertEquals(List.of(), errors(line, "M.sysml").stream().map(SyntaxError::getMessage).toList());
    }

    @Test
    @DisplayName("A line with a syntax error is reported once, and a KerML file is not checked")
    void onlyCleanSysmlTrees() {
        assertEquals(1, errors("part def T : ;", "M.sysml").size());
        assertEquals(List.of(), PARSER.parseString(
            "package K { classifier T; feature x : T; feature part; feature y : part::z; }", "K.kerml").getSyntaxErrors());
    }

    private static SyntaxError only(String line) {
        List<SyntaxError> errors = errors(line, "M.sysml");
        assertEquals(1, errors.size(), line + " -> " + errors);
        return errors.get(0);
    }

    private static List<SyntaxError> errors(String line, String file) {
        return PARSER.parseString("part context {\n" + line + "\n}", file).getSyntaxErrors();
    }
}
